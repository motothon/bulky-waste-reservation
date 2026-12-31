package jp.kakuu.bulkywaste.support;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;
import jp.kakuu.bulkywaste.infra.WebhookSignature;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 試験の世界（時計・決済会社・メール・DB）をまとめて動かし、外から見える結果を読む。 */
public final class World {

  public final JdbcClient jdbc;
  public final MutableClock clock;
  public final FakePaymentGateway gateway;
  public final FakeMailSender mail;
  private final WebhookSignature signature;

  public World(
      JdbcClient jdbc,
      MutableClock clock,
      FakePaymentGateway gateway,
      FakeMailSender mail,
      WebhookSignature signature) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.gateway = gateway;
    this.mail = mail;
    this.signature = signature;
  }

  /** 申し込み・お金の記録・監査ログ・集計を消し、枠を 0 に戻す（試験の DB だけ。トリガーを外して消す）。 */
  public void reset() {
    jdbc.sql(
            """
            SET session_replication_role = replica;
            TRUNCATE reservation_item, refund, payment, payment_event, mail_message, audit_log, daily_settlement,
              reservation RESTART IDENTITY CASCADE;
            UPDATE collection_slot SET reserved_count = 0, reserved_items = 0;
            UPDATE app_user SET must_change_password = false;
            SET session_replication_role = DEFAULT;
            """)
        .update();
    clock.set("2027-04-20T10:00:00");
    gateway.reset();
    mail.reset();
  }

  /** 決済会社の通知の本文（別紙4）。 */
  public static String event(
      String eventId,
      String type,
      String paymentId,
      String orderId,
      int amount,
      String occurredAt) {
    return """
    {"event_id":"%s","type":"%s","payment_id":"%s","order_id":"%s","amount":%d,"occurred_at":"%s"}\
    """
        .formatted(eventId, type, paymentId, orderId, amount, occurredAt);
  }

  public String sign(String body) {
    return signature.sign(body.getBytes(StandardCharsets.UTF_8));
  }

  public static String newEventId() {
    return "evt_" + UUID.randomUUID();
  }

  public String occurredAtNow() {
    return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(clock.japanNow().toOffsetDateTime());
  }

  // ---- 外から見える結果 ----

  public String status(long reservationId) {
    return jdbc.sql("SELECT status FROM reservation WHERE id = :id")
        .param("id", reservationId)
        .query(String.class)
        .single();
  }

  public Map<String, Object> slot(int districtId, LocalDate date) {
    return jdbc.sql(
            "SELECT reserved_count, reserved_items FROM collection_slot WHERE district_id = :d AND collection_date = :date")
        .param("d", districtId)
        .param("date", date)
        .query()
        .singleRow();
  }

  public int slotCount(int districtId, LocalDate date) {
    return ((Number) slot(districtId, date).get("reserved_count")).intValue();
  }

  public int slotItems(int districtId, LocalDate date) {
    return ((Number) slot(districtId, date).get("reserved_items")).intValue();
  }

  /** 枠の数字が、枠を押さえている申し込み（支払い待ち・確定）を数え直した値と一致するか。 */
  public boolean slotsMatchReservations() {
    return jdbc.sql(
                """
                SELECT count(*) FROM collection_slot s
                LEFT JOIN (SELECT r.district_id, r.collection_date, count(DISTINCT r.id) AS c, coalesce(sum(ri.quantity), 0) AS q
                           FROM reservation r JOIN reservation_item ri ON ri.reservation_id = r.id
                           WHERE r.status IN ('AWAITING_PAYMENT', 'CONFIRMED') GROUP BY 1, 2) x
                  ON x.district_id = s.district_id AND x.collection_date = s.collection_date
                WHERE s.reserved_count <> coalesce(x.c, 0) OR s.reserved_items <> coalesce(x.q, 0)
                """)
            .query(Long.class)
            .single()
        == 0;
  }

  public long count(String sql, Object... params) {
    var spec = jdbc.sql(sql);
    for (int i = 0; i < params.length; i++) {
      spec = spec.param(i + 1, params[i]);
    }
    return spec.query(Long.class).single();
  }

  public Instant now() {
    return clock.instant();
  }
}
