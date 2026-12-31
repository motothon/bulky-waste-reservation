package jp.kakuu.bulkywaste.application;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import jp.kakuu.bulkywaste.domain.reservation.CollectionRules;
import jp.kakuu.bulkywaste.domain.reservation.ItemLine;
import jp.kakuu.bulkywaste.domain.reservation.ReservationStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 職員と業者の画面に出す読み取り（依頼書 3.3・3.5）。 */
@Component
public class ScreenQueries {

  /** 職員の一覧の検索条件。空の項目は条件にしない。 */
  public record Search(
      String receptionNumber,
      String name,
      String phone,
      LocalDate collectionDate,
      ReservationStatus status) {}

  public record Row(
      long id,
      String receptionNumber,
      String applicantName,
      String phone,
      String districtName,
      LocalDate collectionDate,
      ReservationStatus status,
      String channel,
      boolean mailUnsent,
      boolean needsAttention) {}

  public record SlotUsage(String districtName, LocalDate date, int count, int items) {
    public int remainingCount() {
      return Slots.MAX_COUNT - count;
    }

    public int remainingItems() {
      return Slots.MAX_ITEMS - items;
    }
  }

  public record Mail(
      long id,
      String kind,
      String toAddress,
      String status,
      Instant createdAt,
      Instant sentAt,
      String lastError) {}

  public record Audit(
      Instant occurredAt, String actorType, String actorName, String action, String detail) {}

  /** 業者の収集リストの 1 行。メールアドレスと金額は出さない（依頼書 3.5）。 */
  public record CollectionRow(
      long id,
      String receptionNumber,
      LocalDate collectionDate,
      String applicantName,
      String address,
      String phone,
      String placement,
      List<ItemLine> items,
      String collectionResult) {}

  static final int LIST_LIMIT = 200;

  /** 「メール未送信」: 送れなかったメールのうち、後から同じ種類のメールが送れていないものがある（依頼書 5.1、U-12）。 */
  static final String MAIL_UNSENT =
      """
      EXISTS (SELECT 1 FROM mail_message m WHERE m.reservation_id = r.id AND m.status = 'FAILED'
        AND NOT EXISTS (SELECT 1 FROM mail_message m2 WHERE m2.reservation_id = m.reservation_id
                        AND m2.kind = m.kind AND m2.id > m.id AND m2.status = 'SENT'))
      """;

  private final JdbcClient jdbc;
  private final Clock clock;
  private final ReservationStore store;

  public ScreenQueries(JdbcClient jdbc, Clock clock, ReservationStore store) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.store = store;
  }

  public List<Row> search(Search s) {
    var where = new ArrayList<String>();
    var sql = new StringBuilder();
    sql.append(
            "SELECT r.id, r.reception_number, r.applicant_name, r.phone, d.name AS dn, r.collection_date, r.status,"
                + " r.channel, r.needs_attention, ")
        .append(MAIL_UNSENT)
        .append(" AS mail_unsent FROM reservation r JOIN district d ON d.id = r.district_id");
    var spec = jdbc.sql("");
    if (notBlank(s.receptionNumber())) {
      where.add("r.reception_number = :no");
    }
    if (notBlank(s.name())) {
      where.add("r.applicant_name LIKE :name ESCAPE '\\'");
    }
    if (notBlank(s.phone())) {
      where.add("regexp_replace(r.phone, '[^0-9]', '', 'g') = :phone");
    }
    if (s.collectionDate() != null) {
      where.add("r.collection_date = :date");
    }
    if (s.status() != null) {
      where.add("r.status = :status");
    }
    if (!where.isEmpty()) {
      sql.append(" WHERE ").append(String.join(" AND ", where));
    }
    sql.append(" ORDER BY r.collection_date, r.id LIMIT ").append(LIST_LIMIT);
    spec = jdbc.sql(sql.toString());
    if (notBlank(s.receptionNumber())) {
      spec = spec.param("no", s.receptionNumber().trim());
    }
    if (notBlank(s.name())) {
      spec = spec.param("name", "%" + likeEscape(s.name().trim()) + "%");
    }
    if (notBlank(s.phone())) {
      spec = spec.param("phone", s.phone().replaceAll("[^0-9]", ""));
    }
    if (s.collectionDate() != null) {
      spec = spec.param("date", s.collectionDate());
    }
    if (s.status() != null) {
      spec = spec.param("status", s.status().name());
    }
    return spec.query((rs, n) ->
            new Row(
                rs.getLong("id"),
                rs.getString("reception_number"),
                rs.getString("applicant_name"),
                rs.getString("phone"),
                rs.getString("dn"),
                rs.getObject("collection_date", LocalDate.class),
                ReservationStatus.valueOf(rs.getString("status")),
                rs.getString("channel"),
                rs.getBoolean("mail_unsent"),
                rs.getBoolean("needs_attention")))
        .list();
  }

  /** 収集日ごとの枠の使い方。日付を指定しなければ今日から 60 日先まで。 */
  public List<SlotUsage> slotUsage(LocalDate date) {
    LocalDate from =
        date != null ? date : jp.kakuu.bulkywaste.domain.time.JapanTime.dateOf(clock.instant());
    LocalDate to = date != null ? date : from.plusDays(60);
    return jdbc.sql(
            """
            SELECT d.name, s.collection_date, s.reserved_count, s.reserved_items
            FROM collection_slot s JOIN district d ON d.id = s.district_id
            WHERE s.collection_date BETWEEN :from AND :to ORDER BY s.collection_date, d.id
            """)
        .param("from", from)
        .param("to", to)
        .query((rs, n) ->
            new SlotUsage(
                rs.getString("name"),
                rs.getObject("collection_date", LocalDate.class),
                rs.getInt("reserved_count"),
                rs.getInt("reserved_items")))
        .list();
  }

  public boolean mailUnsent(long reservationId) {
    return jdbc.sql("SELECT " + MAIL_UNSENT + " FROM reservation r WHERE r.id = :id")
        .param("id", reservationId)
        .query(Boolean.class)
        .single();
  }

  public List<Mail> mails(long reservationId) {
    return jdbc.sql("SELECT * FROM mail_message WHERE reservation_id = :id ORDER BY id")
        .param("id", reservationId)
        .query((rs, n) ->
            new Mail(
                rs.getLong("id"),
                rs.getString("kind"),
                rs.getString("to_address"),
                rs.getString("status"),
                Db.instant(rs, "created_at"),
                Db.instant(rs, "sent_at"),
                rs.getString("last_error")))
        .list();
  }

  public List<Audit> audit(long reservationId) {
    return jdbc.sql(
            """
            SELECT a.occurred_at, a.actor_type, u.display_name, a.action, a.detail::text AS detail
            FROM audit_log a LEFT JOIN app_user u ON u.id = a.actor_user_id
            WHERE a.target_type = 'RESERVATION' AND a.target_id = :id ORDER BY a.id
            """)
        .param("id", String.valueOf(reservationId))
        .query((rs, n) ->
            new Audit(
                Db.instant(rs, "occurred_at"),
                rs.getString("actor_type"),
                rs.getString("display_name"),
                rs.getString("action"),
                rs.getString("detail")))
        .list();
  }

  /** 業者の地区の、今日から 7 日先までの確定済みの申し込み。 */
  public List<CollectionRow> collections(int districtId) {
    Instant now = clock.instant();
    var rows =
        jdbc.sql(
                """
                SELECT r.id, r.reception_number, r.collection_date, r.applicant_name, t.name AS town,
                  r.address_line, r.phone, r.placement, r.collection_result
                FROM reservation r JOIN town t ON t.id = r.town_id
                WHERE r.district_id = :d AND r.status = 'CONFIRMED'
                  AND r.collection_date BETWEEN :from AND :to
                ORDER BY r.collection_date, t.id, r.id
                """)
            .param("d", districtId)
            .param("from", CollectionRules.listFrom(now))
            .param("to", CollectionRules.listTo(now))
            .query((rs, n) ->
                new CollectionRow(
                    rs.getLong("id"),
                    rs.getString("reception_number"),
                    rs.getObject("collection_date", LocalDate.class),
                    rs.getString("applicant_name"),
                    rs.getString("town") + " " + rs.getString("address_line"),
                    rs.getString("phone"),
                    rs.getString("placement"),
                    List.of(),
                    rs.getString("collection_result")))
            .list();
    return rows.stream()
        .map(r ->
            new CollectionRow(
                r.id(),
                r.receptionNumber(),
                r.collectionDate(),
                r.applicantName(),
                r.address(),
                r.phone(),
                r.placement(),
                store.items(r.id()),
                r.collectionResult()))
        .toList();
  }

  public Optional<Integer> vendorDistrict(long userId) {
    return jdbc.sql(
            "SELECT d.id FROM app_user u JOIN district d ON d.vendor_id = u.vendor_id WHERE u.id = :id AND u.role = 'VENDOR'")
        .param("id", userId)
        .query(Integer.class)
        .optional();
  }

  private static boolean notBlank(String s) {
    return s != null && !s.isBlank();
  }

  private static String likeEscape(String s) {
    return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }
}
