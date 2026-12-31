package jp.kakuu.bulkywaste.db;

import static jp.kakuu.bulkywaste.db.DbRejection.CHECK;
import static jp.kakuu.bulkywaste.db.DbRejection.FOREIGN_KEY;
import static jp.kakuu.bulkywaste.db.DbRejection.NOT_NULL;
import static jp.kakuu.bulkywaste.db.DbRejection.PRIVILEGE;
import static jp.kakuu.bulkywaste.db.DbRejection.UNIQUE;
import static jp.kakuu.bulkywaste.db.DbRejection.assertRejected;
import static jp.kakuu.bulkywaste.db.Fixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import jp.kakuu.bulkywaste.domain.calendar.SettlementDay;
import jp.kakuu.bulkywaste.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** 依頼書と第2章の決定のうち、DB の制約で「書けなくした」不正な状態を、実 DB に入れて拒否されることを確かめる。 */
@IntegrationTest
class DatabaseConstraintTest {

  @Autowired JdbcClient jdbc;
  @Autowired TransactionTemplate tx;
  Fixtures fx;

  @BeforeEach
  void setUp() {
    fx = new Fixtures(jdbc);
  }

  @Nested
  class 有効な支払いは1件の申し込みにつき最大1つ_Q4 {

    @Test
    void 有効な支払いを2つ作ると拒否される() {
      long r = fx.reservation();
      fx.payment(r, 2400, "PENDING", true);

      assertRejected(
          UNIQUE,
          "payment_one_current_per_reservation",
          () -> fx.payment(r, 2400, "PENDING", true));
    }

    @Test
    void 無効にした古い支払いは何件あってもよい() {
      long r = fx.reservation();
      fx.payment(r, 3600, "PENDING", false);
      fx.payment(r, 3600, "SUCCEEDED", false);
      fx.payment(r, 2400, "PENDING", true);

      assertThat(
              jdbc.sql("SELECT count(*) FROM payment WHERE reservation_id = :r")
                  .param("r", r)
                  .query(Long.class)
                  .single())
          .isEqualTo(3);
    }
  }

  @Nested
  class 同じ決済通知event_idは1回しか入らない_別紙4 {

    private int receive(String eventId) {
      return jdbc.sql(
              """
              INSERT INTO payment_event (event_id, event_type, provider_payment_id, order_id,
                amount_yen, occurred_at, received_at, raw_body)
              VALUES (:e, 'payment.succeeded', 'pay_x', 'order_x', 2400, :t, :t, '{}')
              ON CONFLICT (event_id) DO NOTHING
              """)
          .param("e", eventId)
          .param("t", T0)
          .update();
    }

    @Test
    void 二回目の同じ通知は入らず_処理済みと分かる() {
      String eventId = Fixtures.unique("evt");

      assertThat(receive(eventId)).isEqualTo(1);
      assertThat(receive(eventId)).isZero();
    }

    @Test
    void 重複を考えない書き方でも主キーで拒否される() {
      String eventId = Fixtures.unique("evt");
      receive(eventId);

      assertRejected(
          UNIQUE,
          "payment_event_pkey",
          () ->
              jdbc.sql(
                      """
                      INSERT INTO payment_event (event_id, event_type, provider_payment_id,
                        order_id, amount_yen, occurred_at, received_at, raw_body)
                      VALUES (:e, 'payment.succeeded', 'pay_x', 'order_x', 2400, :t, :t, '{}')
                      """)
                  .param("e", eventId)
                  .param("t", T0)
                  .update());
    }
  }

  @Nested
  class 返金_Q4_別紙4 {

    @Test
    void 同じrequest_idの返金は2つ作れない() {
      long p = fx.succeededPayment(2000);
      UUID requestId = UUID.randomUUID();
      fx.refund(p, 400, requestId);

      assertRejected(UNIQUE, "refund_request_id_key", () -> fx.refund(p, 400, requestId));
      assertThat(fx.refundReserved(p)).isEqualTo(400);
    }

    @Test
    void 支払いごとの返金の合計は支払額ちょうどまで_超える分は拒否される() {
      long p = fx.succeededPayment(2000);
      fx.refund(p, 1200, UUID.randomUUID());
      fx.refund(p, 800, UUID.randomUUID());

      assertRejected(
          CHECK, "payment_refund_within_amount", () -> fx.refund(p, 1, UUID.randomUUID()));
      assertThat(fx.refundReserved(p)).isEqualTo(2000);
    }

    @Test
    void 返金されないと確定した分は上限に戻る() {
      long p = fx.succeededPayment(2000);
      long failed = fx.refund(p, 2000, UUID.randomUUID());
      jdbc.sql("UPDATE refund SET status = 'FAILED', last_error = '422' WHERE id = :id")
          .param("id", failed)
          .update();

      fx.refund(p, 2000, UUID.randomUUID());
      assertThat(fx.refundReserved(p)).isEqualTo(2000);
    }

    @Test
    void 支払い済みでない支払いは返金できない() {
      long p = fx.payment(fx.reservation(), 2000, "PENDING", true);

      assertRejected(
          CHECK, "refund_requires_succeeded_payment", () -> fx.refund(p, 400, UUID.randomUUID()));
    }

    @Test
    void 返金済みの返金を失敗に戻すことはできない() {
      long p = fx.succeededPayment(2000);
      long r = fx.refund(p, 400, UUID.randomUUID());
      jdbc.sql(
              "UPDATE refund SET status = 'SUCCEEDED', provider_refund_id = :pr, completed_at = :t"
                  + " WHERE id = :id")
          .param("pr", Fixtures.unique("re"))
          .param("t", T0)
          .param("id", r)
          .update();

      assertRejected(
          CHECK,
          "refund_terminal_status",
          () ->
              jdbc.sql("UPDATE refund SET status = 'FAILED', last_error = 'x' WHERE id = :id")
                  .param("id", r)
                  .update());
    }

    @Test
    void 同時に返金を依頼しても合計は支払額を超えない() throws Exception {
      long p = fx.succeededPayment(2000);
      int clients = 10;
      var start = new CountDownLatch(1);
      List<Callable<Boolean>> tasks = new ArrayList<>();
      for (int i = 0; i < clients; i++) {
        tasks.add(() -> {
          start.await();
          try {
            fx.refund(p, 400, UUID.randomUUID());
            return true;
          } catch (RuntimeException e) {
            return false;
          }
        });
      }
      List<Future<Boolean>> results;
      try (var pool = Executors.newFixedThreadPool(clients)) {
        results = tasks.stream().map(pool::submit).toList();
        start.countDown();
      }
      long accepted = 0;
      for (Future<Boolean> f : results) {
        if (f.get()) {
          accepted++;
        }
      }

      assertThat(accepted).isEqualTo(5);
      assertThat(fx.refundReserved(p)).isEqualTo(2000);
      assertThat(
              jdbc.sql("SELECT sum(amount_yen) FROM refund WHERE payment_id = :p")
                  .param("p", p)
                  .query(Long.class)
                  .single())
          .isEqualTo(2000);
    }
  }

  @Nested
  class 金額は円の整数で負にならない {

    @Test
    void 支払額が負なら拒否される() {
      long r = fx.reservation();

      assertRejected(CHECK, "payment_amount_yen_check", () -> fx.payment(r, -1, "PENDING", true));
    }

    @Test
    void 返金額が0なら拒否される() {
      long p = fx.succeededPayment(2000);

      assertRejected(CHECK, "refund_amount_yen_check", () -> fx.refund(p, 0, UUID.randomUUID()));
    }

    @Test
    void 日次集計の入金額が負なら拒否される() {
      assertRejected(
          CHECK,
          "daily_settlement_payment_amount_yen_check",
          () ->
              jdbc.sql(
                      """
                      INSERT INTO daily_settlement (business_date, district_id, payment_count,
                        payment_amount_yen, refund_count, refund_amount_yen, generated_at)
                      VALUES ('2027-04-01', 1, 1, -400, 0, 0, :t)
                      """)
                  .param("t", T0)
                  .update());
    }

    @Test
    void 金額の列はすべて整数型() {
      List<String> nonInteger =
          jdbc.sql(
                  """
                  SELECT table_name || '.' || column_name || ':' || data_type
                  FROM information_schema.columns
                  WHERE table_schema = 'public' AND column_name LIKE '%\\_yen' ESCAPE '\\'
                    AND data_type NOT IN ('integer', 'bigint')
                  """)
              .query(String.class)
              .list();
      List<String> yenColumns =
          jdbc.sql(
                  "SELECT table_name || '.' || column_name FROM information_schema.columns"
                      + " WHERE table_schema = 'public' AND column_name LIKE '%\\_yen' ESCAPE '\\'")
              .query(String.class)
              .list();

      assertThat(nonInteger).isEmpty();
      // 検査の対象が金額の列を取りこぼしていないこと
      assertThat(yenColumns)
          .containsExactlyInAnyOrder(
              "item.fee_yen",
              "reservation_item.unit_fee_yen",
              "payment.amount_yen",
              "payment.refund_reserved_yen",
              "refund.amount_yen",
              "payment_event.amount_yen",
              "daily_settlement.payment_amount_yen",
              "daily_settlement.refund_amount_yen",
              "daily_settlement.net_amount_yen");
    }
  }

  @Nested
  class 一回の申し込みは合わせて10個まで_依頼書3_1 {

    private void addItem(long reservationId, int itemId, int quantity) {
      jdbc.sql(
              "INSERT INTO reservation_item (reservation_id, item_id, quantity, unit_fee_yen)"
                  + " VALUES (:r, :i, :q, 400)")
          .param("r", reservationId)
          .param("i", itemId)
          .param("q", quantity)
          .update();
    }

    @Test
    void 合わせて10個ちょうどは入る() {
      long r = fx.reservation();
      tx.executeWithoutResult(s -> {
        addItem(r, 1, 6);
        addItem(r, 2, 4);
      });

      assertThat(
              jdbc.sql("SELECT sum(quantity) FROM reservation_item WHERE reservation_id = :r")
                  .param("r", r)
                  .query(Long.class)
                  .single())
          .isEqualTo(10);
    }

    @Test
    void 品目を分けても合わせて11個は拒否される() {
      long r = fx.reservation();

      assertRejected(
          CHECK,
          "reservation_item_total_within_limit",
          () ->
              tx.executeWithoutResult(s -> {
                addItem(r, 1, 6);
                addItem(r, 2, 5);
              }));
      assertThat(
              jdbc.sql("SELECT count(*) FROM reservation_item WHERE reservation_id = :r")
                  .param("r", r)
                  .query(Long.class)
                  .single())
          .isZero();
    }

    @Test
    void 受け付けない品目テレビは申し込みに入れられない() {
      long r = fx.reservation();

      assertRejected(
          FOREIGN_KEY, "reservation_item_item_id_item_accepted_fkey", () -> addItem(r, 101, 1));
    }
  }

  @Nested
  class 決済会社の時刻と市が確かめた時刻を別々に持つ_Q5 {

    @Test
    void 二つの時刻を別々に残し_会計の日付は市が確かめた日時で決まる() {
      long r = fx.reservation();
      // 決済会社: 4/30 23:50 JST に支払い。市が確かめたのは通知が届いた 5/1 02:00 JST
      var occurred = OffsetDateTime.of(2027, 4, 30, 23, 50, 0, 0, ZoneOffset.ofHours(9));
      var confirmed = OffsetDateTime.of(2027, 5, 1, 2, 0, 0, 0, ZoneOffset.ofHours(9));
      long p =
          jdbc.sql(
                  """
                  INSERT INTO payment (reservation_id, provider_payment_id, order_id, amount_yen,
                    status, is_current, created_at, provider_occurred_at, confirmed_at)
                  VALUES (:r, :pid, 'o', 2400, 'SUCCEEDED', true, :t0, :occ, :conf) RETURNING id
                  """)
              .param("r", r)
              .param("pid", Fixtures.unique("pay"))
              .param("t0", T0)
              .param("occ", occurred)
              .param("conf", confirmed)
              .query(Long.class)
              .single();

      var row =
          jdbc.sql("SELECT provider_occurred_at, confirmed_at FROM payment WHERE id = :id")
              .param("id", p)
              .query((rs, n) ->
                  List.of(
                      rs.getObject(1, OffsetDateTime.class).toInstant(),
                      rs.getObject(2, OffsetDateTime.class).toInstant()))
              .single();
      assertThat(row.get(0)).isEqualTo(occurred.toInstant());
      assertThat(row.get(1)).isEqualTo(confirmed.toInstant());
      assertThat(SettlementDay.containing(row.get(1)).date()).isEqualTo(LocalDate.of(2027, 5, 1));
      assertThat(SettlementDay.containing(row.get(0)).date()).isEqualTo(LocalDate.of(2027, 4, 30));
    }

    @Test
    void 支払い済みなのに市が確かめた日時が無い行は拒否される() {
      long r = fx.reservation();

      assertRejected(
          CHECK,
          "payment_confirmed_iff_succeeded",
          () ->
              jdbc.sql(
                      """
                      INSERT INTO payment (reservation_id, provider_payment_id, order_id, amount_yen,
                        status, is_current, created_at, provider_occurred_at)
                      VALUES (:r, :pid, 'o', 2400, 'SUCCEEDED', true, :t0, :t0)
                      """)
                  .param("r", r)
                  .param("pid", Fixtures.unique("pay"))
                  .param("t0", T0)
                  .update());
    }
  }

  @Nested
  class 監査ログはだれが_いつ_何をしたかを必須で残す_依頼書6章 {

    private long insertAudit(String actorType, Long userId) {
      return jdbc.sql(
              """
              INSERT INTO audit_log (occurred_at, actor_type, actor_user_id, action, target_type,
                target_id)
              VALUES (:t, :a, :u, 'RESERVATION_CANCELLED', 'RESERVATION', '1') RETURNING id
              """)
          .param("t", T0)
          .param("a", actorType)
          .param("u", userId)
          .query(Long.class)
          .single();
    }

    @Test
    void いつ_が無い記録は拒否される() {
      assertRejected(
          NOT_NULL,
          null,
          () ->
              jdbc.sql(
                      "INSERT INTO audit_log (actor_type, action, target_type, target_id)"
                          + " VALUES ('SYSTEM', 'HOLD_RELEASED', 'RESERVATION', '1')")
                  .update());
    }

    @Test
    void 職員の操作なのに_だれ_が無い記録は拒否される() {
      assertRejected(CHECK, "audit_log_user_actor_has_user", () -> insertAudit("STAFF", null));
    }

    @Test
    void 残した記録は書き換えも削除もできない() {
      long staff =
          jdbc.sql("SELECT id FROM app_user WHERE username = 'staff01'").query(Long.class).single();
      long id = insertAudit("STAFF", staff);

      assertRejected(
          PRIVILEGE,
          null,
          () ->
              jdbc.sql("UPDATE audit_log SET action = 'NOTHING' WHERE id = :id")
                  .param("id", id)
                  .update());
      assertRejected(
          PRIVILEGE,
          null,
          () -> jdbc.sql("DELETE FROM audit_log WHERE id = :id").param("id", id).update());
    }
  }

  @Nested
  class 枠と収集日_依頼書4_1 {

    @Test
    void 枠は30件と60個を超えられない() {
      assertRejected(
          CHECK,
          "slot_count_within_capacity",
          () ->
              jdbc.sql(
                      "UPDATE collection_slot SET reserved_count = 31"
                          + " WHERE district_id = 2 AND collection_date = '2027-06-03'")
                  .update());
      assertRejected(
          CHECK,
          "slot_items_within_capacity",
          () ->
              jdbc.sql(
                      "UPDATE collection_slot SET reserved_items = 61"
                          + " WHERE district_id = 2 AND collection_date = '2027-06-03'")
                  .update());
    }

    @Test
    void 地区の収集曜日でない日には申し込みを作れない() {
      // 5/6（木）は西の収集日で、東の収集日ではない
      assertRejected(
          FOREIGN_KEY,
          "reservation_district_id_collection_date_fkey",
          () ->
              jdbc.sql(
                      """
                      INSERT INTO reservation (reception_number, access_token_hash, district_id,
                        town_id, collection_date, status, hold_expires_at, channel, applicant_name,
                        address_line, phone, email, placement, created_at, updated_at)
                      VALUES (:no, :tok, 1, 1, '2027-05-06', 'AWAITING_PAYMENT', :t, 'ONLINE', 'a',
                        'b', 'c', 'd@example.invalid', 'e', :t, :t)
                      """)
                  .param("no", Fixtures.unique("R"))
                  .param("tok", Fixtures.tokenHash())
                  .param("t", T0)
                  .update());
    }

    @Test
    void 町名と地区の組み合わせが別紙1と違えば拒否される() {
      // 川上町（id=5）は西。東（district_id=1）として申し込めない
      assertRejected(
          FOREIGN_KEY,
          "reservation_town_id_district_id_fkey",
          () ->
              jdbc.sql(
                      """
                      INSERT INTO reservation (reception_number, access_token_hash, district_id,
                        town_id, collection_date, status, hold_expires_at, channel, applicant_name,
                        address_line, phone, email, placement, created_at, updated_at)
                      VALUES (:no, :tok, 1, 5, '2027-05-07', 'AWAITING_PAYMENT', :t, 'ONLINE', 'a',
                        'b', 'c', 'd@example.invalid', 'e', :t, :t)
                      """)
                  .param("no", Fixtures.unique("R"))
                  .param("tok", Fixtures.tokenHash())
                  .param("t", T0)
                  .update());
    }
  }

  @Nested
  class 日次集計は日付と地区で1行_依頼書5_2 {

    @Test
    void 同じ日と地区の集計は2行にならない() {
      String insert =
          """
          INSERT INTO daily_settlement (business_date, district_id, payment_count,
            payment_amount_yen, refund_count, refund_amount_yen, generated_at)
          VALUES ('2027-04-02', 2, 1, 400, 0, 0, :t)
          """;
      jdbc.sql(insert).param("t", T0).update();

      assertRejected(
          UNIQUE, "daily_settlement_pkey", () -> jdbc.sql(insert).param("t", T0).update());
      assertThat(
              jdbc.sql(
                      "SELECT net_amount_yen FROM daily_settlement"
                          + " WHERE business_date = '2027-04-02' AND district_id = 2")
                  .query(Long.class)
                  .single())
          .isEqualTo(400);
    }
  }

  @Nested
  class 敵対レビューで見つかった抜け道 {

    private void addItem(long reservationId, int itemId, int quantity) {
      jdbc.sql(
              "INSERT INTO reservation_item (reservation_id, item_id, quantity, unit_fee_yen)"
                  + " VALUES (:r, :i, :q, 400)")
          .param("r", reservationId)
          .param("i", itemId)
          .param("q", quantity)
          .update();
    }

    /** 2 つのトランザクションが品目を入れ終えてから同時にコミットする。成功した数を返す。 */
    private int concurrentAdds(long reservationId, int firstQty, int secondQty) throws Exception {
      var bothInserted = new CyclicBarrier(2);
      Callable<Boolean> first = () -> add(reservationId, 1, firstQty, bothInserted);
      Callable<Boolean> second = () -> add(reservationId, 2, secondQty, bothInserted);
      try (var pool = Executors.newFixedThreadPool(2)) {
        var a = pool.submit(first);
        var b = pool.submit(second);
        return (a.get(30, TimeUnit.SECONDS) ? 1 : 0) + (b.get(30, TimeUnit.SECONDS) ? 1 : 0);
      }
    }

    private boolean add(long reservationId, int itemId, int qty, CyclicBarrier barrier) {
      try {
        tx.executeWithoutResult(s -> {
          addItem(reservationId, itemId, qty);
          try {
            barrier.await(10, TimeUnit.SECONDS);
          } catch (Exception e) {
            throw new IllegalStateException(e);
          }
        });
        return true;
      } catch (RuntimeException e) {
        return false;
      }
    }

    private long itemTotal(long reservationId) {
      return jdbc.sql(
              "SELECT coalesce(sum(quantity), 0) FROM reservation_item WHERE reservation_id = :r")
          .param("r", reservationId)
          .query(Long.class)
          .single();
    }

    @Test
    void 同じ申し込みへ同時に品目を足しても_10個以内なら両方入る() throws Exception {
      long r = fx.reservation();

      assertThat(concurrentAdds(r, 3, 3)).isEqualTo(2);
      assertThat(itemTotal(r)).isEqualTo(6);
    }

    @Test
    void 同じ申し込みへ同時に品目を足して10個を超えるなら片方だけ入る() throws Exception {
      long r = fx.reservation();

      assertThat(concurrentAdds(r, 6, 6)).isEqualTo(1);
      assertThat(itemTotal(r)).isEqualTo(6);
    }

    private void insertSlot(int district, String date) {
      jdbc.sql(
              "INSERT INTO collection_slot (district_id, collection_date)"
                  + " VALUES (:d, CAST(:date AS date))")
          .param("d", district)
          .param("date", date)
          .update();
    }

    @Test
    void 地区の収集曜日でない日の枠は作れない() {
      // 2027-05-11 は火曜で、西（月・木）の収集日ではない
      assertRejected(
          CHECK, "collection_slot_on_district_weekday", () -> insertSlot(2, "2027-05-11"));
    }

    @Test
    void 試行期間の外の枠は作れない() {
      // 2027-10-01 は金曜（東の曜日）だが、最後の収集日 9/30 より後
      assertRejected(CHECK, "collection_slot_within_trial", () -> insertSlot(1, "2027-10-01"));
      // 2027-04-02 は金曜だが、最初の収集日 4/6 より前
      assertRejected(CHECK, "collection_slot_within_trial", () -> insertSlot(1, "2027-04-02"));
    }

    @Test
    void 支払いの返金の合計を直接書き換えられない() {
      long p = fx.succeededPayment(2000);
      fx.refund(p, 2000, UUID.randomUUID());

      assertRejected(
          CHECK,
          "payment_refund_reserved_by_refunds_only",
          () ->
              jdbc.sql("UPDATE payment SET refund_reserved_yen = 0 WHERE id = :id")
                  .param("id", p)
                  .update());
      assertRejected(
          CHECK, "payment_refund_within_amount", () -> fx.refund(p, 2000, UUID.randomUUID()));
    }

    private void update(String sql, long id) {
      jdbc.sql(sql).param("id", id).update();
    }

    @Test
    void 支払い済みの支払いは状態と市が確かめた日時を変えられず_別の申し込みにも移せない() {
      long p = fx.succeededPayment(2000);

      assertRejected(
          CHECK,
          "payment_succeeded_is_final",
          () ->
              update(
                  "UPDATE payment SET status = 'PENDING', confirmed_at = NULL WHERE id = :id", p));
      assertRejected(
          CHECK,
          "payment_succeeded_is_final",
          () ->
              update("UPDATE payment SET confirmed_at = '2020-01-01T00:00:00Z' WHERE id = :id", p));
      long other = fx.reservation();
      assertRejected(
          CHECK,
          "payment_identity_immutable",
          () ->
              jdbc.sql("UPDATE payment SET reservation_id = :r WHERE id = :id")
                  .param("r", other)
                  .param("id", p)
                  .update());
      assertRejected(
          CHECK,
          "payment_identity_immutable",
          () -> update("UPDATE payment SET provider_payment_id = 'zzz' WHERE id = :id", p));
    }

    @Test
    void 未払いの支払いは支払い済みにできる() {
      long p = fx.payment(fx.reservation(), 2000, "PENDING", true);
      jdbc.sql("UPDATE payment SET status = 'SUCCEEDED', confirmed_at = :t WHERE id = :id")
          .param("t", T0)
          .param("id", p)
          .update();

      assertThat(
              jdbc.sql("SELECT status FROM payment WHERE id = :id")
                  .param("id", p)
                  .query(String.class)
                  .single())
          .isEqualTo("SUCCEEDED");
    }

    @Test
    void 返金済みの返金は完了日時と決済会社の返金IDを書き換えられない() {
      long p = fx.succeededPayment(2000);
      long r = fx.refund(p, 400, UUID.randomUUID());
      jdbc.sql(
              "UPDATE refund SET status = 'SUCCEEDED', provider_refund_id = :pr, completed_at = :t"
                  + " WHERE id = :id")
          .param("pr", Fixtures.unique("re"))
          .param("t", T0)
          .param("id", r)
          .update();

      assertRejected(
          CHECK,
          "refund_succeeded_is_final",
          () ->
              update(
                  "UPDATE refund SET completed_at = completed_at + interval '5 days' WHERE id = :id",
                  r));
      assertRejected(
          CHECK,
          "refund_succeeded_is_final",
          () -> update("UPDATE refund SET provider_refund_id = 'other' WHERE id = :id", r));
    }

    @Test
    void 返金のある支払いを未払いに戻したり金額を変えたりできない() {
      long p = fx.succeededPayment(2000);
      fx.refund(p, 400, UUID.randomUUID());

      assertRejected(
          CHECK,
          "payment_succeeded_is_final",
          () ->
              jdbc.sql("UPDATE payment SET status = 'FAILED', confirmed_at = NULL WHERE id = :id")
                  .param("id", p)
                  .update());
      assertRejected(
          CHECK,
          "payment_amount_immutable",
          () ->
              jdbc.sql("UPDATE payment SET amount_yen = 5000 WHERE id = :id")
                  .param("id", p)
                  .update());
    }

    @Test
    void お金の表はTRUNCATEで消せない() {
      assertRejected(
          PRIVILEGE,
          null,
          () -> jdbc.sql("TRUNCATE payment, refund, payment_event CASCADE").update());
    }
  }
}
