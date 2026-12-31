package jp.kakuu.bulkywaste.flow;

import static jp.kakuu.bulkywaste.flow.Flows.EAST;
import static jp.kakuu.bulkywaste.flow.Flows.MAY_7;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import jp.kakuu.bulkywaste.application.Actor;
import jp.kakuu.bulkywaste.application.RefundService;
import jp.kakuu.bulkywaste.application.ScreenQueries;
import jp.kakuu.bulkywaste.application.SettlementService;
import jp.kakuu.bulkywaste.domain.reservation.RuleViolation;
import jp.kakuu.bulkywaste.support.FakePaymentGateway.RefundBehavior;
import jp.kakuu.bulkywaste.support.WorkflowTest;
import jp.kakuu.bulkywaste.support.World;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/** 返金（依頼書 4.2、Q-6）・メール（5.1）・夜の集計（5.2、別紙3、Q-5・Q-8）。 */
@WorkflowTest
@Import(Flows.class)
class RefundMailSettlementFlowTest {

  @Autowired Flows flows;
  @Autowired World world;
  @Autowired RefundService refunds;
  @Autowired SettlementService settlements;
  @Autowired ScreenQueries queries;

  static final Actor STAFF = Actor.staff(1);

  @BeforeEach
  void reset() {
    world.reset();
  }

  @Test
  void 確定後に取り消すと枠をすぐ戻し全額を返し_返金済みのメールを送る() {
    long id = flows.confirmed();
    assertThat(flows.commands.cancel(id, Actor.RESIDENT)).isEqualTo(2800);
    assertThat(world.slotCount(EAST, MAY_7)).isZero();
    assertThat(flows.refunds(id, "SUCCEEDED")).isEqualTo(1);
    assertThat(flows.mails(id, "RESERVATION_CANCELLED")).isEqualTo(1);
    assertThat(flows.mails(id, "REFUND_COMPLETED")).isEqualTo(1);
  }

  @Test
  void 確定後に品目を減らすと減った分だけ返し_枠の個数を戻す() {
    long id = flows.confirmed();
    assertThat(flows.commands.reduceItems(id, Map.of(10, 1), Actor.RESIDENT)).isEqualTo(800);
    assertThat(world.slotItems(EAST, MAY_7)).isEqualTo(2);
    assertThat(world.slotCount(EAST, MAY_7)).isEqualTo(1);
    assertThat(flows.refundSum(id, "REDUCTION")).isEqualTo(800);
  }

  @Test
  void 返金の返事が無くても取り消しと枠は先に反映し_同じrequest_idで送り直して一度だけ返す() {
    for (var behavior :
        new RefundBehavior[] {
          RefundBehavior.NO_RESPONSE_APPLIED, RefundBehavior.NO_RESPONSE_NOT_APPLIED
        }) {
      world.reset();
      long id = flows.confirmed();
      world.gateway.nextRefunds(behavior);
      flows.commands.cancel(id, Actor.RESIDENT);
      assertThat(world.status(id)).isEqualTo("CANCELLED");
      assertThat(world.slotCount(EAST, MAY_7)).isZero();
      assertThat(flows.refunds(id, "REQUESTED")).as(behavior.name()).isEqualTo(1);
      assertThat(flows.mails(id, "REFUND_COMPLETED")).isZero();

      refunds.retryPending(); // 1 分たつ前は送り直さない
      assertThat(world.gateway.refundCalls()).hasSize(1);
      world.clock.advance(Duration.ofMinutes(1));
      refunds.retryPending();

      var calls = world.gateway.refundCalls();
      assertThat(calls).hasSize(2);
      assertThat(calls.get(1).requestId()).isEqualTo(calls.get(0).requestId());
      String paymentId = calls.get(0).paymentId();
      assertThat(world.gateway.refundedAmount(paymentId)).as(behavior.name()).isEqualTo(2800);
      assertThat(flows.refunds(id, "SUCCEEDED")).isEqualTo(1);
      assertThat(flows.mails(id, "REFUND_COMPLETED")).isEqualTo(1);
    }
  }

  @Test
  void 返金の結果が5回続けて分からなければ職員に印を出す() {
    long id = flows.confirmed();
    world.gateway.nextRefunds(
        RefundBehavior.NO_RESPONSE_NOT_APPLIED,
        RefundBehavior.NO_RESPONSE_NOT_APPLIED,
        RefundBehavior.NO_RESPONSE_NOT_APPLIED,
        RefundBehavior.NO_RESPONSE_NOT_APPLIED,
        RefundBehavior.NO_RESPONSE_NOT_APPLIED);
    flows.commands.cancel(id, Actor.RESIDENT);
    for (int i = 0; i < 3; i++) {
      assertThat(flows.attention(id)).isFalse();
      world.clock.advance(Duration.ofMinutes(1));
      refunds.retryPending();
    }
    world.clock.advance(Duration.ofMinutes(1));
    refunds.retryPending();
    assertThat(flows.attention(id)).isTrue();
  }

  @Test
  void 職員の返金は締め切りの後でもでき_支払額の残りを超えると断る() {
    long id = flows.confirmed();
    world.clock.set("2027-05-07T15:00:00");
    flows.commands.staffRefund(id, 1200, "市の都合で収集できなかった", STAFF);
    assertThat(flows.refundSum(id, "STAFF_DISCRETION")).isEqualTo(1200);
    assertThatThrownBy(() -> flows.commands.staffRefund(id, 1601, "残りを超える", STAFF))
        .isInstanceOfSatisfying(
            RuleViolation.class,
            e -> assertThat(e.kind()).isEqualTo(RuleViolation.Kind.REFUND_EXCEEDS_PAID));
    flows.commands.staffRefund(id, 1600, "残りの全額", STAFF);
    var paymentId = world.gateway.refundCalls().getFirst().paymentId();
    assertThat(world.gateway.refundedAmount(paymentId)).isEqualTo(2800);
    assertThat(world.gateway.refundCalls()).hasSize(2);
  }

  @Test
  void 締め切りの後は住民も職員も取り消せない() {
    long id = flows.confirmed();
    world.clock.set("2027-04-30T17:00:00");
    for (Actor a : new Actor[] {Actor.RESIDENT, STAFF}) {
      assertThatThrownBy(() -> flows.commands.cancel(id, a))
          .isInstanceOfSatisfying(
              RuleViolation.class,
              e -> assertThat(e.kind()).isEqualTo(RuleViolation.Kind.CHANGE_DEADLINE_PASSED));
    }
  }

  @Test
  void 収集日を変えると枠が移り_新しい日が満杯なら元の日のまま() {
    long id = flows.confirmed();
    LocalDate may11 = LocalDate.of(2027, 5, 11);
    flows.commands.changeDate(id, may11, Actor.RESIDENT);
    assertThat(world.slotCount(EAST, MAY_7)).isZero();
    assertThat(world.slotCount(EAST, may11)).isEqualTo(1);
    for (int i = 0; i < 30; i++) {
      flows.apply(MAY_7, Map.of(1, 1));
    }
    assertThatThrownBy(() -> flows.commands.changeDate(id, MAY_7, Actor.RESIDENT))
        .isInstanceOfSatisfying(
            RuleViolation.class, e -> assertThat(e.kind()).isEqualTo(RuleViolation.Kind.SLOT_FULL));
    assertThat(
            world
                .jdbc
                .sql("SELECT collection_date FROM reservation WHERE id = :id")
                .param("id", id)
                .query(LocalDate.class)
                .single())
        .isEqualTo(may11);
    assertThat(world.slotsMatchReservations()).isTrue();
  }

  @Test
  void メールが送れなくても申し込みは残り_未送信の印が出て_送り直すと消える() {
    world.mail.failing(true);
    var c = flows.applyDefault();
    assertThat(world.status(c.reservationId())).isEqualTo("AWAITING_PAYMENT");
    assertThat(queries.mailUnsent(c.reservationId())).isTrue();
    assertThat(world.count("SELECT count(*) FROM audit_log WHERE action = 'MAIL_FAILED'"))
        .isEqualTo(1);
    long mailId =
        world.count("SELECT id FROM mail_message WHERE reservation_id = ?", c.reservationId());
    world.mail.failing(false);
    flows.commands.resendMail(c.reservationId(), mailId, STAFF);
    assertThat(queries.mailUnsent(c.reservationId())).isFalse();
    // 送り直したメールの URL は新しい URL。前の URL では開けない
    assertThat(world.mail.sent().getLast().getText()).doesNotContain(c.token()).contains("/r/");
    assertThat(
            world.count(
                "SELECT count(*) FROM mail_message WHERE body LIKE ?", "%" + c.token() + "%"))
        .isZero();
  }

  @Test
  void 夜の集計は市が確かめた日に入れ_何回作っても同じで_動かなかった日も作る() {
    LocalDate may14 = LocalDate.of(2027, 5, 14); // 4/30 の夜でも申し込める東の日
    world.clock.set("2027-04-30T23:59:00");
    var a = flows.apply(may14, Map.of(10, 2, 16, 1));
    var pa = flows.startPayment(a.reservationId());
    world.clock.set("2027-04-30T23:59:59");
    flows.paidAndNotified(pa); // 4/30 の入金 2,800 円
    world.clock.set("2027-05-01T00:00:00");
    long b = flows.apply(may14, Map.of(10, 2, 16, 1)).reservationId();
    flows.paidAndNotified(flows.startPayment(b)); // 5/1 の入金 2,800 円
    flows.commands.reduceItems(b, Map.of(10, 1), Actor.RESIDENT); // 5/1 の返金 800 円
    flows.commands.reduceItems(b, Map.of(10, 0), Actor.RESIDENT); // 5/1 の返金 800 円（取引の数で 2 件）

    world.clock.set("2027-05-03T00:59:59");
    assertThat(settlements.catchUp()).last().isEqualTo(LocalDate.of(2027, 5, 1));
    assertThat(settlements.rows(LocalDate.of(2027, 4, 30)))
        .extracting(r ->
            r.districtName()
                + ":"
                + r.paymentCount()
                + ":"
                + r.paymentYen()
                + ":"
                + r.refundCount()
                + ":"
                + r.refundYen())
        .containsExactly("東:1:2800:0:0", "西:0:0:0:0");
    var may1 = settlements.rows(LocalDate.of(2027, 5, 1));
    assertThat(may1.getFirst().refundCount()).isEqualTo(2);
    assertThat(may1.getFirst().netYen()).isEqualTo(2800 - 1600);
    assertThat(world.count("SELECT count(*) FROM daily_settlement")).isEqualTo(31 * 2);

    settlements.generate(LocalDate.of(2027, 5, 1));
    assertThat(settlements.rows(LocalDate.of(2027, 5, 1))).isEqualTo(may1);
    assertThat(settlements.catchUp()).isEmpty();
    world.clock.set("2027-05-03T01:00:00");
    assertThat(settlements.catchUp()).containsExactly(LocalDate.of(2027, 5, 2));

    String csv = new String(SettlementService.csv(may1), StandardCharsets.UTF_8);
    assertThat(csv)
        .startsWith("\uFEFF日付,地区,入金件数,入金額,返金件数,返金額,差引額\r\n")
        .contains("2027-05-01,東,1,2800,2,1600,1200\r\n")
        .endsWith("2027-05-01,西,0,0,0,0,0\r\n");
  }
}
