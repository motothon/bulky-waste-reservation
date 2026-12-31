package jp.kakuu.bulkywaste.db;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 制約の試験で使う、制約を満たす最小の行。試験ごとに一意な値で作る。 */
final class Fixtures {

  static final OffsetDateTime T0 = OffsetDateTime.of(2027, 4, 20, 10, 0, 0, 0, ZoneOffset.UTC);
  static final LocalDate EAST_FRIDAY = LocalDate.of(2027, 5, 7);
  private static final AtomicLong SEQ = new AtomicLong();

  private final JdbcClient jdbc;

  Fixtures(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  static String unique(String prefix) {
    return prefix + "-" + SEQ.incrementAndGet() + "-" + UUID.randomUUID();
  }

  static byte[] tokenHash() {
    byte[] b = new byte[32];
    new java.security.SecureRandom().nextBytes(b);
    return b;
  }

  long reservation() {
    return jdbc.sql(
            """
            INSERT INTO reservation (reception_number, access_token_hash, district_id, town_id,
              collection_date, status, hold_expires_at, channel, applicant_name, address_line, phone,
              email, placement, created_at, updated_at)
            VALUES (:no, :tok, 1, 1, :date, 'AWAITING_PAYMENT', :hold, 'ONLINE', '架空 太郎', '1-2-3',
              '000-0000-0000', 'taro@example.invalid', '玄関前', :t0, :t0)
            RETURNING id
            """)
        .param("no", unique("R"))
        .param("tok", tokenHash())
        .param("date", EAST_FRIDAY)
        .param("hold", T0.plusMinutes(30))
        .param("t0", T0)
        .query(Long.class)
        .single();
  }

  long payment(long reservationId, int amount, String status, boolean current) {
    return jdbc.sql(
            """
            INSERT INTO payment (reservation_id, provider_payment_id, order_id, amount_yen, status,
              is_current, created_at, confirmed_at)
            VALUES (:r, :pid, :oid, :amount, :status, :current, :t0, :confirmed)
            RETURNING id
            """)
        .param("r", reservationId)
        .param("pid", unique("pay"))
        .param("oid", unique("order"))
        .param("amount", amount)
        .param("status", status)
        .param("current", current)
        .param("t0", T0)
        .param("confirmed", "SUCCEEDED".equals(status) ? T0.plusMinutes(5) : null)
        .query(Long.class)
        .single();
  }

  long succeededPayment(int amount) {
    return payment(reservation(), amount, "SUCCEEDED", true);
  }

  long refund(long paymentId, int amount, UUID requestId) {
    return jdbc.sql(
            """
            INSERT INTO refund (payment_id, request_id, amount_yen, status, reason_code, requested_at)
            VALUES (:p, :rid, :amount, 'REQUESTED', 'CANCELLATION', :t0)
            RETURNING id
            """)
        .param("p", paymentId)
        .param("rid", requestId)
        .param("amount", amount)
        .param("t0", T0)
        .query(Long.class)
        .single();
  }

  int refundReserved(long paymentId) {
    return jdbc.sql("SELECT refund_reserved_yen FROM payment WHERE id = :id")
        .param("id", paymentId)
        .query(Integer.class)
        .single();
  }

  static Instant instant(OffsetDateTime t) {
    return t.toInstant();
  }
}
