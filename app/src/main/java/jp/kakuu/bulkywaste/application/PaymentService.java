package jp.kakuu.bulkywaste.application;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import jp.kakuu.bulkywaste.application.PaymentGateway.ProviderStatus;
import jp.kakuu.bulkywaste.application.ReservationStore.Payment;
import jp.kakuu.bulkywaste.application.ReservationStore.PaymentStatus;
import jp.kakuu.bulkywaste.application.ReservationStore.Reservation;
import jp.kakuu.bulkywaste.domain.reservation.ChangeRules;
import jp.kakuu.bulkywaste.domain.reservation.ItemLine;
import jp.kakuu.bulkywaste.domain.reservation.ReservationStatus;
import jp.kakuu.bulkywaste.domain.reservation.RuleViolation;
import jp.kakuu.bulkywaste.domain.reservation.SucceededPaymentDecision;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 支払いを始める・支払いの結果を受ける（別紙4、Q-1・Q-3・Q-4）。
 *
 * <p>結果は、決済会社の通知・住民が戻ってきたときの照会・見回りの照会のどれから届いても、同じ {@link #applyResult} を通る。
 * 支払いの行がすでに支払い済み（または失敗）なら何もしないので、同じ通知が 2 回届いても二重に確定しない。
 */
@Service
public class PaymentService {

  private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

  /** 通知から届いた支払いの結果。 */
  public record PaymentEvent(
      String eventId,
      String type,
      String providerPaymentId,
      String orderId,
      int amountYen,
      Instant occurredAt,
      String rawBody) {}

  public enum EventResult {
    PROCESSED,
    DUPLICATE,
    UNKNOWN_PAYMENT
  }

  private final JdbcClient jdbc;
  private final Clock clock;
  private final TransactionTemplate tx;
  private final PaymentGateway gateway;
  private final ReservationStore store;
  private final Slots slots;
  private final ChangeRules rules;
  private final RefundService refunds;
  private final AuditLog audit;
  private final Mails mails;
  private final AppProperties properties;

  public PaymentService(
      JdbcClient jdbc,
      Clock clock,
      TransactionTemplate tx,
      PaymentGateway gateway,
      ReservationStore store,
      Slots slots,
      ChangeRules rules,
      RefundService refunds,
      AuditLog audit,
      Mails mails,
      AppProperties properties) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.tx = tx;
    this.gateway = gateway;
    this.store = store;
    this.slots = slots;
    this.rules = rules;
    this.refunds = refunds;
    this.audit = audit;
    this.mails = mails;
    this.properties = properties;
  }

  /**
   * 支払いを始め、決済会社の画面の URL を返す。前の支払いは無効にする（1 件につき有効な支払いは最新の 1 つ。Q-4）。
   *
   * @throws RuleViolation 支払い待ちでない・締め切りを過ぎた
   * @throws PaymentGateway.GatewayUnavailable 決済会社に届かない
   */
  public String startPayment(long reservationId) {
    var before =
        tx.execute(s -> {
          var r = store.find(reservationId).orElseThrow();
          requirePayable(r);
          return Map.entry(r, ItemLine.totalYen(store.items(reservationId)));
        });
    Reservation r = before.getKey();
    int amount = before.getValue();
    String orderId = r.receptionNumber() + "-" + UUID.randomUUID().toString().substring(0, 8);
    var created =
        gateway.createPayment(
            orderId, amount, properties.publicBaseUrl() + "/payment-return?order=" + orderId);
    tx.executeWithoutResult(s -> {
      var locked = store.lock(reservationId).orElseThrow();
      requirePayable(locked);
      int currentAmount = ItemLine.totalYen(store.items(reservationId));
      if (currentAmount != amount) {
        // 支払いを作っている間に品目が減った。この支払いは使わない
        throw new RuleViolation(RuleViolation.Kind.PAYMENT_NOT_STARTABLE);
      }
      jdbc.sql("UPDATE payment SET is_current = false WHERE reservation_id = :r AND is_current")
          .param("r", reservationId)
          .update();
      long paymentId =
          jdbc.sql(
                  """
                  INSERT INTO payment (reservation_id, provider_payment_id, order_id, amount_yen, status,
                    is_current, created_at)
                  VALUES (:r, :pid, :oid, :amount, 'PENDING', true, :at) RETURNING id
                  """)
              .param("r", reservationId)
              .param("pid", created.paymentId())
              .param("oid", orderId)
              .param("amount", amount)
              .param("at", Db.ts(clock.instant()))
              .query(Long.class)
              .single();
      audit.record(
          Actor.RESIDENT,
          "PAYMENT_STARTED",
          "RESERVATION",
          reservationId,
          Map.of("payment_id", paymentId, "amount_yen", amount, "order_id", orderId));
    });
    return created.payUrl();
  }

  private void requirePayable(Reservation r) {
    Instant now = clock.instant();
    boolean holdActive = r.holdExpiresAt() != null && now.isBefore(r.holdExpiresAt());
    if (r.status() != ReservationStatus.AWAITING_PAYMENT
        || !holdActive
        || !rules.applicationOpen(r.collectionDate(), now)) {
      throw new RuleViolation(RuleViolation.Kind.PAYMENT_NOT_STARTABLE);
    }
  }

  /** 決済会社の通知。同じ event_id は 1 回だけ処理する（ON CONFLICT DO NOTHING）。 */
  public EventResult handleEvent(PaymentEvent event) {
    return tx.execute(s -> {
      int inserted =
          jdbc.sql(
                  """
                  INSERT INTO payment_event (event_id, event_type, provider_payment_id, order_id, amount_yen,
                    occurred_at, received_at, raw_body)
                  VALUES (:id, :type, :pid, :oid, :amount, :occurred, :received, :raw)
                  ON CONFLICT (event_id) DO NOTHING
                  """)
              .param("id", event.eventId())
              .param("type", event.type())
              .param("pid", event.providerPaymentId())
              .param("oid", event.orderId())
              .param("amount", event.amountYen())
              .param("occurred", Db.ts(event.occurredAt()))
              .param("received", Db.ts(clock.instant()))
              .param("raw", event.rawBody())
              .update();
      if (inserted == 0) {
        return EventResult.DUPLICATE;
      }
      var status =
          "payment.succeeded".equals(event.type())
              ? ProviderStatus.SUCCEEDED
              : ProviderStatus.FAILED;
      boolean known =
          applyResultInTx(
              event.providerPaymentId(),
              status,
              event.amountYen(),
              event.occurredAt(),
              Actor.PAYMENT_PROVIDER);
      return known ? EventResult.PROCESSED : EventResult.UNKNOWN_PAYMENT;
    });
  }

  /** 決済会社に今の状態を照会して反映する（画面を閉じても支払いが済んでいることがある。別紙4）。 */
  public Optional<PaymentStatus> reconcile(String providerPaymentId) {
    PaymentGateway.PaymentState state;
    try {
      state = gateway.getPayment(providerPaymentId);
    } catch (PaymentGateway.GatewayUnavailable e) {
      log.info("支払いを照会できませんでした payment={}: {}", providerPaymentId, e.getMessage());
      return Optional.empty();
    }
    if (state.status() == ProviderStatus.PENDING) {
      return Optional.of(PaymentStatus.PENDING);
    }
    tx.executeWithoutResult(s ->
        applyResultInTx(providerPaymentId, state.status(), state.amountYen(), null, Actor.SYSTEM));
    return store.paymentByProviderId(providerPaymentId).map(Payment::status);
  }

  /**
   * @return 支払いを知っていたか
   */
  private boolean applyResultInTx(
      String providerPaymentId,
      ProviderStatus status,
      int amountYen,
      Instant occurredAt,
      Actor actor) {
    var found = store.paymentByProviderId(providerPaymentId);
    if (found.isEmpty()) {
      log.warn("知らない支払いの結果が届きました payment={}", providerPaymentId);
      return false;
    }
    long reservationId = found.get().reservationId();
    Reservation r = store.lock(reservationId).orElseThrow();
    Payment p =
        jdbc.sql("SELECT * FROM payment WHERE id = :id FOR UPDATE")
            .param("id", found.get().id())
            .query(ReservationStore.PAYMENT)
            .single();
    if (p.status() != PaymentStatus.PENDING) {
      if (occurredAt != null && p.status() == PaymentStatus.SUCCEEDED) {
        // 照会で先に確かめ、通知が後から届いた。決済会社の時刻だけを残す（会計の日付は変えない）
        jdbc.sql(
                "UPDATE payment SET provider_occurred_at = :o WHERE id = :id AND provider_occurred_at IS NULL")
            .param("o", Db.ts(occurredAt))
            .param("id", p.id())
            .update();
      }
      return true;
    }
    if (status == ProviderStatus.FAILED) {
      jdbc.sql("UPDATE payment SET status = 'FAILED', provider_occurred_at = :o WHERE id = :id")
          .param("o", Db.ts(occurredAt))
          .param("id", p.id())
          .update();
      audit.record(
          actor, "PAYMENT_FAILED", "RESERVATION", reservationId, Map.of("payment_id", p.id()));
      return true;
    }
    if (amountYen != p.amountYen()) {
      store.flagAttention(
          reservationId,
          "支払い "
              + p.providerPaymentId()
              + " の金額が合いません（決済会社 "
              + Mails.yen(amountYen)
              + "・市 "
              + Mails.yen(p.amountYen())
              + "）");
      audit.record(
          actor,
          "PAYMENT_AMOUNT_MISMATCH",
          "RESERVATION",
          reservationId,
          Map.of(
              "payment_id", p.id(), "provider_amount_yen", amountYen, "amount_yen", p.amountYen()));
      return true;
    }
    Instant now = clock.instant();
    jdbc.sql(
            "UPDATE payment SET status = 'SUCCEEDED', confirmed_at = :now, provider_occurred_at = :o WHERE id = :id")
        .param("now", Db.ts(now))
        .param("o", Db.ts(occurredAt))
        .param("id", p.id())
        .update();
    audit.record(
        actor,
        "PAYMENT_SUCCEEDED",
        "RESERVATION",
        reservationId,
        Map.of("payment_id", p.id(), "amount_yen", p.amountYen()));
    Payment succeeded = store.paymentByProviderId(providerPaymentId).orElseThrow();
    var decision =
        SucceededPaymentDecision.decide(
            r.status(), p.current(), rules.applicationOpen(r.collectionDate(), now));
    var items = store.items(reservationId);
    int quantity = ItemLine.totalQuantity(items);
    switch (decision) {
      case SucceededPaymentDecision.Confirm c -> confirm(r, succeeded, actor);
      case SucceededPaymentDecision.ConfirmIfSlotAvailable c -> {
        if (slots.acquire(r.districtId(), r.collectionDate(), quantity)) {
          confirm(r, succeeded, actor);
        } else {
          cancelAndRefund(
              r,
              succeeded,
              jp.kakuu.bulkywaste.domain.reservation.CancelReason.LATE_PAYMENT,
              jp.kakuu.bulkywaste.domain.reservation.RefundReason.LATE_PAYMENT,
              quantity,
              "支払いの期限（30 分）の後に入金があり、枠が埋まっていたため全額を返金します");
        }
      }
      case SucceededPaymentDecision.CancelAndRefund c ->
          cancelAndRefund(
              r,
              succeeded,
              c.cancelReason(),
              c.refundReason(),
              quantity,
              "申し込みの締め切りの後に入金があったため、取り消して全額を返金します");
      case SucceededPaymentDecision.RefundOnly c -> {
        refunds.request(succeeded, succeeded.amountYen(), c.refundReason(), null, Actor.SYSTEM);
        store.flagAttention(
            reservationId,
            "確定に使えない入金 "
                + Mails.yen(succeeded.amountYen())
                + " を自動で返金します（"
                + c.refundReason().label()
                + "）");
      }
    }
    return true;
  }

  private void confirm(Reservation r, Payment payment, Actor actor) {
    jdbc.sql(
            "UPDATE reservation SET status = 'CONFIRMED', hold_expires_at = NULL, updated_at = :now WHERE id = :id")
        .param("now", Db.ts(clock.instant()))
        .param("id", r.id())
        .update();
    var detail = new HashMap<String, Object>();
    detail.put("from", r.status().name());
    detail.put("payment_id", payment.id());
    audit.record(actor, "RESERVATION_CONFIRMED", "RESERVATION", r.id(), detail);
    mails.paymentCompleted(store.find(r.id()).orElseThrow(), payment.amountYen());
  }

  private void cancelAndRefund(
      Reservation r,
      Payment payment,
      jp.kakuu.bulkywaste.domain.reservation.CancelReason cancelReason,
      jp.kakuu.bulkywaste.domain.reservation.RefundReason refundReason,
      int quantity,
      String why) {
    Instant now = clock.instant();
    if (r.status().holdsSlot()) {
      slots.release(r.districtId(), r.collectionDate(), 1, quantity);
    }
    jdbc.sql(
            """
            UPDATE reservation SET status = 'CANCELLED', cancel_reason = :reason, cancelled_at = :now,
              hold_expires_at = NULL, updated_at = :now WHERE id = :id
            """)
        .param("reason", cancelReason.name())
        .param("now", Db.ts(now))
        .param("id", r.id())
        .update();
    audit.record(
        Actor.SYSTEM,
        "RESERVATION_CANCELLED",
        "RESERVATION",
        r.id(),
        Map.of("from", r.status().name(), "reason", cancelReason.name()));
    refunds.request(payment, payment.amountYen(), refundReason, null, Actor.SYSTEM);
    store.flagAttention(r.id(), why);
    mails.cancelled(store.find(r.id()).orElseThrow(), why, payment.amountYen());
  }
}
