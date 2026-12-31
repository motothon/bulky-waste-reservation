package jp.kakuu.bulkywaste.flow;

import java.time.LocalDate;
import java.util.Map;
import jp.kakuu.bulkywaste.application.Actor;
import jp.kakuu.bulkywaste.application.PaymentGateway.ProviderStatus;
import jp.kakuu.bulkywaste.application.PaymentService;
import jp.kakuu.bulkywaste.application.ReservationCommands;
import jp.kakuu.bulkywaste.support.FakePaymentGateway;
import jp.kakuu.bulkywaste.support.World;

/**
 * 試験で使う操作の並び（申し込む・支払いを始める・決済会社の通知を届ける）。業務の入口だけを呼ぶ。
 *
 * <p>@Component にしない（試験のクラスもアプリの部品探しに入り、World の無い試験の文脈で起動できなくなる）。各試験で @Import する。
 */
class Flows {

  static final LocalDate MAY_7 = LocalDate.of(2027, 5, 7); // 東（火・金）
  static final int EAST = 1;

  final World world;
  final ReservationCommands commands;
  final PaymentService payments;

  Flows(World world, ReservationCommands commands, PaymentService payments) {
    this.world = world;
    this.commands = commands;
    this.payments = payments;
  }

  ReservationCommands.Created apply(LocalDate date, Map<Integer, Integer> quantities) {
    return apply(1, date, quantities);
  }

  ReservationCommands.Created apply(int townId, LocalDate date, Map<Integer, Integer> quantities) {
    return commands.apply(
        new ReservationCommands.Application(
            townId,
            date,
            quantities,
            "架空 太郎",
            "1-2-3",
            "090-0000-0000",
            "taro@example.invalid",
            "玄関の前"),
        Actor.RESIDENT);
  }

  /** 自転車 2 個・たんす 1 個（2,800 円・3 個）。 */
  ReservationCommands.Created applyDefault() {
    return apply(MAY_7, Map.of(10, 2, 16, 1));
  }

  /** 支払いを始め、決済会社の支払い ID を返す。 */
  FakePaymentGateway.Payment startPayment(long reservationId) {
    String url = payments.startPayment(reservationId);
    return world.gateway.payment(url.substring(url.lastIndexOf('/') + 1));
  }

  /** 決済会社で払われ、通知が届く。 */
  PaymentService.EventResult paidAndNotified(FakePaymentGateway.Payment p) {
    world.gateway.complete(p.paymentId(), ProviderStatus.SUCCEEDED);
    return notify(p, World.newEventId(), "payment.succeeded", p.amount());
  }

  PaymentService.EventResult notify(
      FakePaymentGateway.Payment p, String eventId, String type, int amount) {
    String body =
        World.event(eventId, type, p.paymentId(), p.orderId(), amount, world.occurredAtNow());
    return payments.handleEvent(
        new PaymentService.PaymentEvent(
            eventId, type, p.paymentId(), p.orderId(), amount, world.now(), body));
  }

  long confirmed() {
    var c = applyDefault();
    paidAndNotified(startPayment(c.reservationId()));
    return c.reservationId();
  }

  long refunds(long reservationId, String status) {
    return world.count(
        "SELECT count(*) FROM refund f JOIN payment p ON p.id = f.payment_id WHERE p.reservation_id = ? AND f.status = ?",
        reservationId,
        status);
  }

  long refundSum(long reservationId, String reason) {
    return world.count(
        "SELECT coalesce(sum(f.amount_yen),0) FROM refund f JOIN payment p ON p.id = f.payment_id WHERE p.reservation_id = ? AND f.reason_code = ?",
        reservationId,
        reason);
  }

  boolean attention(long reservationId) {
    return world.count(
            "SELECT count(*) FROM reservation WHERE id = ? AND needs_attention", reservationId)
        == 1;
  }

  String cancelReason(long reservationId) {
    return world
        .jdbc
        .sql("SELECT cancel_reason FROM reservation WHERE id = :id")
        .param("id", reservationId)
        .query(String.class)
        .single();
  }

  long mails(long reservationId, String kind) {
    return world.count(
        "SELECT count(*) FROM mail_message WHERE reservation_id = ? AND kind = ? AND status = 'SENT'",
        reservationId,
        kind);
  }
}
