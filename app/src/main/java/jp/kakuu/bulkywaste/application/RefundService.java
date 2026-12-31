package jp.kakuu.bulkywaste.application;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import jp.kakuu.bulkywaste.application.PaymentGateway.RefundOutcome;
import jp.kakuu.bulkywaste.domain.reservation.RefundReason;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 返金（依頼書 4.2、Q-6）。業務の変更と同じトランザクションで REQUESTED の行を作り（合計は DB のトリガーが支払額までに止める）、 コミットした後に決済会社へ送る。
 *
 * <p>返事が無いときは REQUESTED のまま残し、見回りが同じ request_id で送り直す（二重には返金されない）。 返金済みと分かってからメールを送り、CSV
 * の返金日もその日時にする。
 */
@Service
public class RefundService {

  /** 送り直しの間隔。 */
  static final Duration RETRY_AFTER = Duration.ofMinutes(1);

  /** この回数を超えて分からないままなら、職員に印を出す（送り直しは続ける）。 */
  static final int ATTENTION_AFTER_ATTEMPTS = 5;

  private final JdbcClient jdbc;
  private final Clock clock;
  private final PaymentGateway gateway;
  private final TransactionTemplate tx;
  private final AuditLog audit;
  private final ReservationStore store;
  private final Mails mails;
  private final AfterCommit afterCommit;

  public RefundService(
      JdbcClient jdbc,
      Clock clock,
      PaymentGateway gateway,
      TransactionTemplate tx,
      AuditLog audit,
      ReservationStore store,
      Mails mails,
      AfterCommit afterCommit) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.gateway = gateway;
    this.tx = tx;
    this.audit = audit;
    this.store = store;
    this.mails = mails;
    this.afterCommit = afterCommit;
  }

  /** 呼ぶ側のトランザクションの中で返金を依頼する。コミットした後に送る。 */
  public long request(
      ReservationStore.Payment payment,
      int amountYen,
      RefundReason reason,
      String note,
      Actor actor) {
    UUID requestId = UUID.randomUUID();
    long id =
        jdbc.sql(
                """
                INSERT INTO refund (payment_id, request_id, amount_yen, status, reason_code, reason_note,
                  requested_by_user_id, requested_at)
                VALUES (:p, :rid, :amount, 'REQUESTED', :reason, :note, :user, :at) RETURNING id
                """)
            .param("p", payment.id())
            .param("rid", requestId)
            .param("amount", amountYen)
            .param("reason", reason.name())
            .param("note", note)
            .param("user", actor.isStaff() ? actor.userId() : null)
            .param("at", Db.ts(clock.instant()))
            .query(Long.class)
            .single();
    audit.record(
        actor,
        "REFUND_REQUESTED",
        "RESERVATION",
        payment.reservationId(),
        Map.of(
            "refund_id", id,
            "payment_id", payment.id(),
            "amount_yen", amountYen,
            "reason", reason.name(),
            "request_id", requestId.toString()));
    afterCommit.run(() -> send(id));
    return id;
  }

  /** 1 回送る。トランザクションの外で決済会社を呼び、結果だけを短いトランザクションで書く。 */
  public void send(long refundId) {
    var target =
        jdbc.sql(
                """
                SELECT f.status, f.amount_yen, f.request_id::text AS request_id, p.provider_payment_id
                FROM refund f JOIN payment p ON p.id = f.payment_id WHERE f.id = :id
                """)
            .param("id", refundId)
            .query()
            .singleRow();
    if (!"REQUESTED".equals(target.get("status"))) {
      return;
    }
    RefundOutcome outcome =
        gateway.refund(
            (String) target.get("provider_payment_id"),
            ((Number) target.get("amount_yen")).intValue(),
            (String) target.get("request_id"));
    tx.executeWithoutResult(s -> record(refundId, outcome));
  }

  private void record(long refundId, RefundOutcome outcome) {
    var now = Db.ts(clock.instant());
    var refund =
        jdbc.sql(
                "SELECT f.*, p.reservation_id FROM refund f JOIN payment p ON p.id = f.payment_id WHERE f.id = :id FOR UPDATE OF f")
            .param("id", refundId)
            .query((rs, n) ->
                Map.entry(ReservationStore.REFUND.mapRow(rs, n), rs.getLong("reservation_id")))
            .single();
    var row = refund.getKey();
    long reservationId = refund.getValue();
    if (!"REQUESTED".equals(row.status())) {
      return;
    }
    switch (outcome) {
      case RefundOutcome.Succeeded s -> {
        jdbc.sql(
                """
                UPDATE refund SET status = 'SUCCEEDED', completed_at = :at, provider_refund_id = :pid,
                  attempt_count = attempt_count + 1, last_attempt_at = :at, last_error = NULL
                WHERE id = :id
                """)
            .param("at", now)
            .param("pid", s.refundId())
            .param("id", refundId)
            .update();
        audit.record(
            Actor.PAYMENT_PROVIDER,
            "REFUND_SUCCEEDED",
            "RESERVATION",
            reservationId,
            Map.of(
                "refund_id",
                refundId,
                "amount_yen",
                row.amountYen(),
                "provider_refund_id",
                s.refundId()));
        var reservation = store.find(reservationId).orElseThrow();
        mails.refundCompleted(
            reservation, row.amountYen(), RefundReason.valueOf(row.reasonCode()).label());
      }
      case RefundOutcome.Rejected r -> {
        String error = "決済会社が断りました（HTTP " + r.httpStatus() + "）: " + truncate(r.message());
        jdbc.sql(
                """
                UPDATE refund SET status = 'FAILED', attempt_count = attempt_count + 1, last_attempt_at = :at,
                  last_error = :err WHERE id = :id
                """)
            .param("at", now)
            .param("err", error)
            .param("id", refundId)
            .update();
        store.flagAttention(reservationId, "返金 " + Mails.yen(row.amountYen()) + " が決済会社に断られました");
        audit.record(
            Actor.PAYMENT_PROVIDER,
            "REFUND_FAILED",
            "RESERVATION",
            reservationId,
            Map.of("refund_id", refundId, "error", error));
      }
      case RefundOutcome.Unknown u -> {
        int attempts = row.attemptCount() + 1;
        jdbc.sql(
                """
                UPDATE refund SET attempt_count = :n, last_attempt_at = :at, last_error = :err WHERE id = :id
                """)
            .param("n", attempts)
            .param("at", now)
            .param("err", "返事がありません（同じ request_id で送り直します）: " + truncate(u.message()))
            .param("id", refundId)
            .update();
        if (attempts == ATTENTION_AFTER_ATTEMPTS) {
          store.flagAttention(
              reservationId,
              "返金 " + Mails.yen(row.amountYen()) + " の結果が " + attempts + " 回続けて分かりません");
        }
      }
    }
  }

  /** 見回り：返事の無かった返金を送り直す。 */
  public int retryPending() {
    List<Long> ids =
        jdbc.sql(
                """
                SELECT id FROM refund WHERE status = 'REQUESTED'
                  AND (last_attempt_at IS NULL OR last_attempt_at <= :before)
                ORDER BY id LIMIT 100
                """)
            .param("before", Db.ts(clock.instant().minus(RETRY_AFTER)))
            .query(Long.class)
            .list();
    ids.forEach(this::send);
    return ids.size();
  }

  private static String truncate(String s) {
    if (s == null) {
      return "";
    }
    return s.length() > 300 ? s.substring(0, 300) : s;
  }
}
