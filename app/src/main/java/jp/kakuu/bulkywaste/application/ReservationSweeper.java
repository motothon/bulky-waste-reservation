package jp.kakuu.bulkywaste.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import jp.kakuu.bulkywaste.domain.reservation.CancelReason;
import jp.kakuu.bulkywaste.domain.reservation.ChangeRules;
import jp.kakuu.bulkywaste.domain.reservation.ItemLine;
import jp.kakuu.bulkywaste.domain.reservation.ReservationStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 見回り（依頼書 4.1、Q-1・Q-3）。
 *
 * <ul>
 *   <li>支払いの途中の申し込みは、先に決済会社へ照会する（画面を閉じても払われていることがある）
 *   <li>申し込みの締め切りを過ぎても未払いなら取り消して枠を空ける（Q-3）
 *   <li>30 分を過ぎても未払いなら枠を空ける（Q-1）。遅れて入金が届いたら {@link PaymentService} が扱う
 * </ul>
 */
@Service
public class ReservationSweeper {

  /** 通知が来ていない支払いを照会しはじめるまでの時間。 */
  static final Duration POLL_AFTER = Duration.ofMinutes(1);

  /** 枠を空けた後も、遅れた入金を照会し続ける時間。 */
  static final Duration POLL_EXPIRED_FOR = Duration.ofHours(6);

  private record Candidate(
      long id, LocalDate collectionDate, Instant holdExpiresAt, String status) {}

  private final JdbcClient jdbc;
  private final Clock clock;
  private final TransactionTemplate tx;
  private final ReservationStore store;
  private final Slots slots;
  private final ChangeRules rules;
  private final PaymentService payments;
  private final AuditLog audit;
  private final Mails mails;

  public ReservationSweeper(
      JdbcClient jdbc,
      Clock clock,
      TransactionTemplate tx,
      ReservationStore store,
      Slots slots,
      ChangeRules rules,
      PaymentService payments,
      AuditLog audit,
      Mails mails) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.tx = tx;
    this.store = store;
    this.slots = slots;
    this.rules = rules;
    this.payments = payments;
    this.audit = audit;
    this.mails = mails;
  }

  public void sweep() {
    pollPendingPayments();
    Instant now = clock.instant();
    List<Candidate> awaiting =
        jdbc.sql(
                "SELECT id, collection_date, hold_expires_at, status FROM reservation WHERE status = 'AWAITING_PAYMENT'")
            .query((rs, n) ->
                new Candidate(
                    rs.getLong("id"),
                    rs.getObject("collection_date", LocalDate.class),
                    Db.instant(rs, "hold_expires_at"),
                    rs.getString("status")))
            .list();
    for (Candidate c : awaiting) {
      boolean deadlinePassed = !rules.applicationOpen(c.collectionDate(), now);
      boolean holdExpired = !now.isBefore(c.holdExpiresAt());
      if (deadlinePassed || holdExpired) {
        // 枠を空ける直前にもう一度照会する（照会できなければ、そのまま空ける）
        store
            .currentPayment(c.id())
            .filter(p -> p.status() == ReservationStore.PaymentStatus.PENDING)
            .ifPresent(p -> payments.reconcile(p.providerPaymentId()));
        tx.executeWithoutResult(s -> release(c.id()));
      }
    }
  }

  /** 支払いの途中で通知がまだの支払いを照会する。 */
  void pollPendingPayments() {
    Instant now = clock.instant();
    List<String> pending =
        jdbc.sql(
                """
                SELECT p.provider_payment_id FROM payment p JOIN reservation r ON r.id = p.reservation_id
                WHERE p.is_current AND p.status = 'PENDING' AND p.created_at <= :pollAfter
                  AND (r.status = 'AWAITING_PAYMENT'
                       OR (r.status = 'HOLD_EXPIRED' AND p.created_at >= :expiredSince))
                ORDER BY p.id LIMIT 100
                """)
            .param("pollAfter", Db.ts(now.minus(POLL_AFTER)))
            .param("expiredSince", Db.ts(now.minus(POLL_EXPIRED_FOR)))
            .query(String.class)
            .list();
    pending.forEach(payments::reconcile);
  }

  private void release(long reservationId) {
    var r = store.lock(reservationId).orElseThrow();
    if (r.status() != ReservationStatus.AWAITING_PAYMENT) {
      return;
    }
    Instant now = clock.instant();
    boolean deadlinePassed = !rules.applicationOpen(r.collectionDate(), now);
    boolean holdExpired = !now.isBefore(r.holdExpiresAt());
    if (!deadlinePassed && !holdExpired) {
      return;
    }
    var items = store.items(reservationId);
    slots.release(r.districtId(), r.collectionDate(), 1, ItemLine.totalQuantity(items));
    if (deadlinePassed) {
      jdbc.sql(
              """
              UPDATE reservation SET status = 'CANCELLED', cancel_reason = :reason, cancelled_at = :now,
                hold_expires_at = NULL, updated_at = :now WHERE id = :id
              """)
          .param("reason", CancelReason.DEADLINE.name())
          .param("now", Db.ts(now))
          .param("id", reservationId)
          .update();
      jdbc.sql(
              "UPDATE payment SET is_current = false WHERE reservation_id = :r AND is_current AND status <> 'SUCCEEDED'")
          .param("r", reservationId)
          .update();
      audit.record(
          Actor.SYSTEM,
          "RESERVATION_CANCELLED",
          "RESERVATION",
          reservationId,
          Map.of("from", r.status().name(), "reason", CancelReason.DEADLINE.name()));
      mails.cancelled(r, "申し込みの締め切りまでに支払いが確かめられませんでした", 0);
    } else {
      jdbc.sql("UPDATE reservation SET status = 'HOLD_EXPIRED', updated_at = :now WHERE id = :id")
          .param("now", Db.ts(now))
          .param("id", reservationId)
          .update();
      audit.record(Actor.SYSTEM, "HOLD_EXPIRED", "RESERVATION", reservationId, Map.of());
    }
  }
}
