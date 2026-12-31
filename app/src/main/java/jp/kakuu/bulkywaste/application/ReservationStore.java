package jp.kakuu.bulkywaste.application;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import jp.kakuu.bulkywaste.domain.reservation.CancelReason;
import jp.kakuu.bulkywaste.domain.reservation.ItemLine;
import jp.kakuu.bulkywaste.domain.reservation.ReservationStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 申し込み・品目・支払い・返金の読み書き。状態を変える前に {@link #lock} で申し込みの行を押さえる。 */
@Component
public class ReservationStore {

  public record Reservation(
      long id,
      String receptionNumber,
      int districtId,
      String districtName,
      int townId,
      String townName,
      LocalDate collectionDate,
      ReservationStatus status,
      Instant holdExpiresAt,
      String channel,
      String applicantName,
      String addressLine,
      String phone,
      String email,
      String placement,
      Instant createdAt,
      CancelReason cancelReason,
      boolean needsAttention,
      String attentionNote,
      String collectionResult,
      Instant collectionResultAt) {}

  public enum PaymentStatus {
    PENDING,
    SUCCEEDED,
    FAILED
  }

  public record Payment(
      long id,
      long reservationId,
      String providerPaymentId,
      String orderId,
      int amountYen,
      PaymentStatus status,
      boolean current,
      Instant createdAt,
      Instant confirmedAt,
      int refundReservedYen) {

    public int refundableYen() {
      return status == PaymentStatus.SUCCEEDED ? amountYen - refundReservedYen : 0;
    }
  }

  public record Refund(
      long id,
      long paymentId,
      String requestId,
      int amountYen,
      String status,
      String reasonCode,
      String reasonNote,
      Instant requestedAt,
      Instant completedAt,
      int attemptCount,
      String lastError) {}

  private static final String SELECT_RESERVATION =
      """
      SELECT r.*, d.name AS district_name, t.name AS town_name
      FROM reservation r JOIN district d ON d.id = r.district_id JOIN town t ON t.id = r.town_id
      """;

  static final RowMapper<Reservation> RESERVATION =
      (rs, n) ->
          new Reservation(
              rs.getLong("id"),
              rs.getString("reception_number"),
              rs.getInt("district_id"),
              rs.getString("district_name"),
              rs.getInt("town_id"),
              rs.getString("town_name"),
              rs.getObject("collection_date", LocalDate.class),
              ReservationStatus.valueOf(rs.getString("status")),
              Db.instant(rs, "hold_expires_at"),
              rs.getString("channel"),
              rs.getString("applicant_name"),
              rs.getString("address_line"),
              rs.getString("phone"),
              rs.getString("email"),
              rs.getString("placement"),
              Db.instant(rs, "created_at"),
              rs.getString("cancel_reason") == null
                  ? null
                  : CancelReason.valueOf(rs.getString("cancel_reason")),
              rs.getBoolean("needs_attention"),
              rs.getString("attention_note"),
              rs.getString("collection_result"),
              Db.instant(rs, "collection_result_at"));

  static final RowMapper<Payment> PAYMENT =
      (rs, n) ->
          new Payment(
              rs.getLong("id"),
              rs.getLong("reservation_id"),
              rs.getString("provider_payment_id"),
              rs.getString("order_id"),
              rs.getInt("amount_yen"),
              PaymentStatus.valueOf(rs.getString("status")),
              rs.getBoolean("is_current"),
              Db.instant(rs, "created_at"),
              Db.instant(rs, "confirmed_at"),
              rs.getInt("refund_reserved_yen"));

  static final RowMapper<Refund> REFUND =
      (rs, n) ->
          new Refund(
              rs.getLong("id"),
              rs.getLong("payment_id"),
              rs.getString("request_id"),
              rs.getInt("amount_yen"),
              rs.getString("status"),
              rs.getString("reason_code"),
              rs.getString("reason_note"),
              Db.instant(rs, "requested_at"),
              Db.instant(rs, "completed_at"),
              rs.getInt("attempt_count"),
              rs.getString("last_error"));

  private final JdbcClient jdbc;

  public ReservationStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** 申し込みの行を押さえてから読む。同じ申し込みへの変更・通知・見回りは、ここで順番待ちになる。 */
  public Optional<Reservation> lock(long id) {
    jdbc.sql("SELECT id FROM reservation WHERE id = :id FOR UPDATE")
        .param("id", id)
        .query()
        .listOfRows();
    return find(id);
  }

  public Optional<Reservation> find(long id) {
    return jdbc.sql(SELECT_RESERVATION + " WHERE r.id = :id")
        .param("id", id)
        .query(RESERVATION)
        .optional();
  }

  public Optional<Reservation> findByToken(String token) {
    if (!AccessToken.looksValid(token)) {
      return Optional.empty();
    }
    return jdbc.sql(SELECT_RESERVATION + " WHERE r.access_token_hash = :h")
        .param("h", AccessToken.hash(token))
        .query(RESERVATION)
        .optional();
  }

  public List<ItemLine> items(long reservationId) {
    return jdbc.sql(
            """
            SELECT ri.item_id, i.name, ri.unit_fee_yen, ri.quantity
            FROM reservation_item ri JOIN item i ON i.id = ri.item_id
            WHERE ri.reservation_id = :id ORDER BY ri.item_id
            """)
        .param("id", reservationId)
        .query((rs, n) ->
            new ItemLine(
                rs.getInt("item_id"),
                rs.getString("name"),
                rs.getInt("unit_fee_yen"),
                rs.getInt("quantity")))
        .list();
  }

  public List<Payment> payments(long reservationId) {
    return jdbc.sql("SELECT * FROM payment WHERE reservation_id = :id ORDER BY id")
        .param("id", reservationId)
        .query(PAYMENT)
        .list();
  }

  public Optional<Payment> currentPayment(long reservationId) {
    return jdbc.sql("SELECT * FROM payment WHERE reservation_id = :id AND is_current")
        .param("id", reservationId)
        .query(PAYMENT)
        .optional();
  }

  public Optional<Payment> paymentByProviderId(String providerPaymentId) {
    return jdbc.sql("SELECT * FROM payment WHERE provider_payment_id = :p")
        .param("p", providerPaymentId)
        .query(PAYMENT)
        .optional();
  }

  public Optional<Payment> paymentByOrderId(String orderId) {
    return jdbc.sql("SELECT * FROM payment WHERE order_id = :o ORDER BY id DESC LIMIT 1")
        .param("o", orderId)
        .query(PAYMENT)
        .optional();
  }

  public List<Refund> refunds(long reservationId) {
    return jdbc.sql(
            """
            SELECT f.* FROM refund f JOIN payment p ON p.id = f.payment_id
            WHERE p.reservation_id = :id ORDER BY f.id
            """)
        .param("id", reservationId)
        .query(REFUND)
        .list();
  }

  public void flagAttention(long reservationId, String note) {
    jdbc.sql(
            """
            UPDATE reservation SET needs_attention = true,
              attention_note = CASE WHEN needs_attention AND attention_note IS NOT NULL
                                    THEN attention_note || ' / ' || :note ELSE :note END
            WHERE id = :id
            """)
        .param("note", note)
        .param("id", reservationId)
        .update();
  }
}
