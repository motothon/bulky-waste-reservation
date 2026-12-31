package jp.kakuu.bulkywaste.flow;

import static jp.kakuu.bulkywaste.flow.Flows.EAST;
import static jp.kakuu.bulkywaste.flow.Flows.MAY_7;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import jp.kakuu.bulkywaste.application.PaymentGateway.ProviderStatus;
import jp.kakuu.bulkywaste.application.PaymentService.EventResult;
import jp.kakuu.bulkywaste.application.ReservationSweeper;
import jp.kakuu.bulkywaste.domain.reservation.RuleViolation;
import jp.kakuu.bulkywaste.support.WorkflowTest;
import jp.kakuu.bulkywaste.support.World;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/** 支払いの結果の扱い（依頼書 4.1・4.2、別紙4、Q-1・Q-3・Q-4）。 */
@WorkflowTest
@Import(Flows.class)
class PaymentFlowTest {

  @Autowired Flows flows;
  @Autowired World world;
  @Autowired ReservationSweeper sweeper;

  @BeforeEach
  void reset() {
    world.reset();
  }

  @Test
  void a_30分以内に払われると確定し_枠はそのまま() {
    var c = flows.applyDefault();
    var p = flows.startPayment(c.reservationId());
    world.clock.advance(Duration.ofMinutes(29));
    assertThat(flows.paidAndNotified(p)).isEqualTo(EventResult.PROCESSED);
    assertThat(world.status(c.reservationId())).isEqualTo("CONFIRMED");
    assertThat(world.slotCount(EAST, MAY_7)).isEqualTo(1);
    assertThat(world.slotItems(EAST, MAY_7)).isEqualTo(3);
    assertThat(flows.mails(c.reservationId(), "PAYMENT_COMPLETED")).isEqualTo(1);
  }

  @Test
  void b_30分ちょうどで枠を空け_29分59秒では空けない() {
    var c = flows.applyDefault();
    flows.startPayment(c.reservationId());
    world.clock.advance(Duration.ofMinutes(30).minusSeconds(1));
    sweeper.sweep();
    assertThat(world.status(c.reservationId())).isEqualTo("AWAITING_PAYMENT");
    world.clock.advance(Duration.ofSeconds(1));
    sweeper.sweep();
    assertThat(world.status(c.reservationId())).isEqualTo("HOLD_EXPIRED");
    assertThat(world.slotCount(EAST, MAY_7)).isZero();
    assertThat(world.slotItems(EAST, MAY_7)).isZero();
  }

  @Test
  void b_枠を空けた後の入金は_枠が残っていれば取り直して確定する() {
    var c = flows.applyDefault();
    var p = flows.startPayment(c.reservationId());
    world.clock.advance(Duration.ofMinutes(31));
    sweeper.sweep();
    world.clock.advance(Duration.ofHours(2));
    flows.paidAndNotified(p);
    assertThat(world.status(c.reservationId())).isEqualTo("CONFIRMED");
    assertThat(world.slotCount(EAST, MAY_7)).isEqualTo(1);
    assertThat(world.slotsMatchReservations()).isTrue();
  }

  @Test
  void b_枠を空けた後の入金で_枠が埋まっていれば取り消して全額を返し_職員に印を出す() {
    var c = flows.applyDefault();
    var p = flows.startPayment(c.reservationId());
    world.clock.advance(Duration.ofMinutes(31));
    sweeper.sweep();
    for (int i = 0; i < 30; i++) {
      flows.apply(MAY_7, Map.of(1, 1));
    }
    flows.paidAndNotified(p);
    long id = c.reservationId();
    assertThat(world.status(id)).isEqualTo("CANCELLED");
    assertThat(flows.cancelReason(id)).isEqualTo("LATE_PAYMENT");
    assertThat(flows.refundSum(id, "LATE_PAYMENT")).isEqualTo(2800);
    assertThat(world.gateway.refundedAmount(p.paymentId())).isEqualTo(2800);
    assertThat(flows.attention(id)).isTrue();
    assertThat(flows.mails(id, "REFUND_COMPLETED")).isEqualTo(1);
    assertThat(world.slotCount(EAST, MAY_7)).isEqualTo(30);
    assertThat(world.slotsMatchReservations()).isTrue();
  }

  @Test
  void c_同じ通知が2回届いても1回だけ処理する() {
    var c = flows.applyDefault();
    var p = flows.startPayment(c.reservationId());
    world.gateway.complete(p.paymentId(), ProviderStatus.SUCCEEDED);
    String eventId = World.newEventId();
    assertThat(flows.notify(p, eventId, "payment.succeeded", 2800))
        .isEqualTo(EventResult.PROCESSED);
    assertThat(flows.notify(p, eventId, "payment.succeeded", 2800))
        .isEqualTo(EventResult.DUPLICATE);
    assertThat(flows.mails(c.reservationId(), "PAYMENT_COMPLETED")).isEqualTo(1);
    assertThat(world.count("SELECT count(*) FROM payment_event WHERE event_id = ?", eventId))
        .isEqualTo(1);
  }

  @Test
  void c_照会で先に確定した後に通知が届いても二重に確定せず_決済会社の時刻だけ残す() {
    var c = flows.applyDefault();
    var p = flows.startPayment(c.reservationId());
    world.gateway.complete(p.paymentId(), ProviderStatus.SUCCEEDED);
    flows.payments.reconcile(p.paymentId());
    assertThat(world.status(c.reservationId())).isEqualTo("CONFIRMED");
    world.clock.advance(Duration.ofHours(3));
    flows.notify(p, World.newEventId(), "payment.succeeded", 2800);
    assertThat(flows.mails(c.reservationId(), "PAYMENT_COMPLETED")).isEqualTo(1);
    assertThat(
            world.count(
                "SELECT count(*) FROM payment WHERE provider_payment_id = ? AND provider_occurred_at IS NOT NULL",
                p.paymentId()))
        .isEqualTo(1);
    assertThat(world.count("SELECT count(*) FROM refund")).isZero();
  }

  @Test
  void d_申し込みの締め切り後に払われたら取り消して全額を返す() {
    world.clock.set("2027-04-28T16:50:00");
    var c = flows.applyDefault();
    var p = flows.startPayment(c.reservationId());
    world.clock.set("2027-04-28T17:10:00");
    flows.paidAndNotified(p);
    long id = c.reservationId();
    assertThat(world.status(id)).isEqualTo("CANCELLED");
    assertThat(flows.cancelReason(id)).isEqualTo("DEADLINE");
    assertThat(flows.refundSum(id, "AFTER_DEADLINE")).isEqualTo(2800);
    assertThat(world.slotCount(EAST, MAY_7)).isZero();
  }

  @Test
  void d_締め切りの17時ちょうどに未払いなら見回りが取り消す_16時59分59秒では取り消さない() {
    world.clock.set("2027-04-28T16:50:00");
    var c = flows.applyDefault();
    world.clock.set("2027-04-28T16:59:59");
    sweeper.sweep();
    assertThat(world.status(c.reservationId())).isEqualTo("AWAITING_PAYMENT");
    world.clock.set("2027-04-28T17:00:00");
    sweeper.sweep();
    assertThat(world.status(c.reservationId())).isEqualTo("CANCELLED");
    assertThat(flows.cancelReason(c.reservationId())).isEqualTo("DEADLINE");
    assertThat(world.slotCount(EAST, MAY_7)).isZero();
  }

  @Test
  void e_古い支払い画面から払われた分は全額を返し_新しい支払いで確定する() {
    var c = flows.applyDefault();
    var oldPay = flows.startPayment(c.reservationId());
    var newPay = flows.startPayment(c.reservationId());
    flows.paidAndNotified(oldPay);
    assertThat(world.status(c.reservationId())).isEqualTo("AWAITING_PAYMENT");
    assertThat(world.gateway.refundedAmount(oldPay.paymentId())).isEqualTo(2800);
    flows.paidAndNotified(newPay);
    assertThat(world.status(c.reservationId())).isEqualTo("CONFIRMED");
    assertThat(world.gateway.refundedAmount(newPay.paymentId())).isZero();
  }

  @Test
  void e_支払い中に品目を減らすと前の支払いは無効になり_払われたら全額を返す() {
    var c = flows.applyDefault();
    var oldPay = flows.startPayment(c.reservationId());
    flows.commands.reduceItems(
        c.reservationId(), Map.of(10, 1), jp.kakuu.bulkywaste.application.Actor.RESIDENT);
    var newPay = flows.startPayment(c.reservationId());
    assertThat(newPay.amount()).isEqualTo(2000);
    flows.paidAndNotified(oldPay);
    flows.paidAndNotified(newPay);
    assertThat(world.status(c.reservationId())).isEqualTo("CONFIRMED");
    assertThat(world.gateway.refundedAmount(oldPay.paymentId())).isEqualTo(2800);
    assertThat(world.slotItems(EAST, MAY_7)).isEqualTo(2);
  }

  @Test
  void 支払いに失敗したら支払い待ちのままで_もう一度払える() {
    var c = flows.applyDefault();
    var p = flows.startPayment(c.reservationId());
    world.gateway.complete(p.paymentId(), ProviderStatus.FAILED);
    flows.notify(p, World.newEventId(), "payment.failed", 2800);
    assertThat(world.status(c.reservationId())).isEqualTo("AWAITING_PAYMENT");
    flows.paidAndNotified(flows.startPayment(c.reservationId()));
    assertThat(world.status(c.reservationId())).isEqualTo("CONFIRMED");
  }

  @Test
  void 金額が合わない通知では確定せず_職員に印を出す() {
    var c = flows.applyDefault();
    var p = flows.startPayment(c.reservationId());
    world.gateway.complete(p.paymentId(), ProviderStatus.SUCCEEDED);
    flows.notify(p, World.newEventId(), "payment.succeeded", 100);
    assertThat(world.status(c.reservationId())).isEqualTo("AWAITING_PAYMENT");
    assertThat(flows.attention(c.reservationId())).isTrue();
  }

  @Test
  void 知らない支払いの通知は記録して処理しない() {
    var p =
        new jp.kakuu.bulkywaste.support.FakePaymentGateway.Payment("pay_unknown", "o-1", 400, "x");
    assertThat(flows.notify(p, World.newEventId(), "payment.succeeded", 400))
        .isEqualTo(EventResult.UNKNOWN_PAYMENT);
  }

  @Test
  void 画面を閉じても_見回りの照会で支払い済みが分かれば確定する() {
    var c = flows.applyDefault();
    var p = flows.startPayment(c.reservationId());
    world.gateway.complete(p.paymentId(), ProviderStatus.SUCCEEDED);
    world.clock.advance(Duration.ofMinutes(2));
    sweeper.sweep();
    assertThat(world.status(c.reservationId())).isEqualTo("CONFIRMED");
  }

  @Test
  void 期限が切れた申し込みは支払いを始められない() {
    var c = flows.applyDefault();
    world.clock.advance(Duration.ofMinutes(30));
    assertThatThrownBy(() -> flows.startPayment(c.reservationId()))
        .isInstanceOfSatisfying(
            RuleViolation.class,
            e -> assertThat(e.kind()).isEqualTo(RuleViolation.Kind.PAYMENT_NOT_STARTABLE));
  }
}
