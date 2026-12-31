package jp.kakuu.bulkywaste.flow;

import static jp.kakuu.bulkywaste.flow.Flows.EAST;
import static jp.kakuu.bulkywaste.flow.Flows.MAY_7;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import jp.kakuu.bulkywaste.application.PaymentGateway.ProviderStatus;
import jp.kakuu.bulkywaste.domain.reservation.RuleViolation;
import jp.kakuu.bulkywaste.support.WorkflowTest;
import jp.kakuu.bulkywaste.support.World;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/** 同時に押されても、枠を超えて受けない・二重に確定しない（依頼書 3.1・4.1）。 */
@WorkflowTest
@Import(Flows.class)
class ConcurrencyTest {

  @Autowired Flows flows;
  @Autowired World world;

  @BeforeEach
  void reset() {
    world.reset();
  }

  /** 全員そろってから一斉に動かし、成功・失敗の結果を集める。 */
  private static <T> List<Object> race(int n, Callable<T> task) throws Exception {
    var start = new CountDownLatch(1);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var futures = new ArrayList<Future<Object>>();
      for (int i = 0; i < n; i++) {
        futures.add(
            pool.submit(() -> {
              start.await();
              try {
                return (Object) task.call();
              } catch (RuleViolation e) {
                return e.kind();
              }
            }));
      }
      start.countDown();
      var results = new ArrayList<Object>();
      for (var f : futures) {
        results.add(f.get());
      }
      return results;
    }
  }

  @Test
  void 同じ日に40人が同時に申し込むと30人だけ受け_残りは満杯() throws Exception {
    var results = race(40, () -> flows.apply(MAY_7, Map.of(1, 1)));
    assertThat(results).filteredOn(r -> r == RuleViolation.Kind.SLOT_FULL).hasSize(10);
    assertThat(world.slotCount(EAST, MAY_7)).isEqualTo(30);
    assertThat(world.count("SELECT count(*) FROM reservation")).isEqualTo(30);
    assertThat(world.slotsMatchReservations()).isTrue();
  }

  @Test
  void 品目10個の申し込みが7人同時なら6人だけ受ける() throws Exception {
    var results = race(7, () -> flows.apply(MAY_7, Map.of(1, 10)));
    assertThat(results).filteredOn(r -> r == RuleViolation.Kind.SLOT_FULL).hasSize(1);
    assertThat(world.slotItems(EAST, MAY_7)).isEqualTo(60);
    assertThat(world.slotsMatchReservations()).isTrue();
  }

  @Test
  void 同じ通知が10本同時に届いても_別のIDの通知が混ざっても_確定とメールは1回() throws Exception {
    var c = flows.applyDefault();
    var p = flows.startPayment(c.reservationId());
    world.gateway.complete(p.paymentId(), ProviderStatus.SUCCEEDED);
    String sameId = World.newEventId();
    var counter = new java.util.concurrent.atomic.AtomicInteger();
    race(
        10,
        () ->
            flows.notify(
                p,
                counter.getAndIncrement() % 2 == 0 ? sameId : World.newEventId(),
                "payment.succeeded",
                p.amount()));
    assertThat(world.status(c.reservationId())).isEqualTo("CONFIRMED");
    assertThat(flows.mails(c.reservationId(), "PAYMENT_COMPLETED")).isEqualTo(1);
    assertThat(world.count("SELECT count(*) FROM payment WHERE status = 'SUCCEEDED'")).isEqualTo(1);
    assertThat(flows.refunds(c.reservationId(), "SUCCEEDED")).isZero();
  }

  @Test
  void 取り消しと品目を減らす操作が同時でも_返金は払った額を超えない() throws Exception {
    long id = flows.confirmed();
    var counter = new java.util.concurrent.atomic.AtomicInteger();
    race(
        6,
        () ->
            counter.getAndIncrement() % 2 == 0
                ? flows.commands.cancel(id, jp.kakuu.bulkywaste.application.Actor.RESIDENT)
                : flows.commands.reduceItems(
                    id, Map.of(10, 1), jp.kakuu.bulkywaste.application.Actor.RESIDENT));
    assertThat(world.status(id)).isEqualTo("CANCELLED");
    assertThat(world.count("SELECT coalesce(sum(amount_yen),0) FROM refund")).isEqualTo(2800);
    assertThat(world.slotCount(EAST, MAY_7)).isZero();
    assertThat(world.slotsMatchReservations()).isTrue();
  }
}
