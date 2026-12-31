package jp.kakuu.bulkywaste.application;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import jp.kakuu.bulkywaste.domain.calendar.BusinessCalendar;
import jp.kakuu.bulkywaste.domain.calendar.ReceptionPolicy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 町名・品目・選べる収集日（別紙1・2、依頼書 3.1）。 */
@Component
public class Catalog {

  public record Town(int id, String name, int districtId, String districtName) {}

  public record Item(
      int id, String name, boolean accepted, Integer feeYen, String rejectionReason) {}

  /** 選べる収集日。{@code full} は枠がいっぱいで、表には出すが選べない。 */
  public record DateOption(
      LocalDate date, int remainingCount, int remainingItems, Instant applicationDeadline) {
    public boolean full() {
      return remainingCount <= 0 || remainingItems <= 0;
    }
  }

  private final JdbcClient jdbc;
  private final Clock clock;
  private final ReceptionPolicy receptionPolicy;
  private final BusinessCalendar calendar;

  public Catalog(
      JdbcClient jdbc, Clock clock, ReceptionPolicy receptionPolicy, BusinessCalendar calendar) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.receptionPolicy = receptionPolicy;
    this.calendar = calendar;
  }

  public List<Town> towns() {
    return jdbc.sql(
            "SELECT t.id, t.name, t.district_id, d.name AS dn FROM town t JOIN district d ON d.id = t.district_id ORDER BY t.id")
        .query((rs, n) ->
            new Town(
                rs.getInt("id"),
                rs.getString("name"),
                rs.getInt("district_id"),
                rs.getString("dn")))
        .list();
  }

  public Optional<Town> town(int id) {
    return towns().stream().filter(t -> t.id() == id).findFirst();
  }

  public List<Item> items() {
    return jdbc.sql("SELECT * FROM item ORDER BY accepted DESC, fee_yen, id")
        .query((rs, n) ->
            new Item(
                rs.getInt("id"),
                rs.getString("name"),
                rs.getBoolean("accepted"),
                (Integer) rs.getObject("fee_yen"),
                rs.getString("rejection_reason")))
        .list();
  }

  /** 地区の、今申し込める収集日（枠がいっぱいの日も含めて返す）。 */
  public List<DateOption> selectableDates(int districtId) {
    Instant now = clock.instant();
    if (!receptionPolicy.acceptsNewApplicationsAt(now)) {
      return List.of();
    }
    return jdbc
        .sql(
            "SELECT collection_date, reserved_count, reserved_items FROM collection_slot WHERE district_id = :d ORDER BY collection_date")
        .param("d", districtId)
        .query((rs, n) ->
            new DateOption(
                rs.getObject("collection_date", LocalDate.class),
                Slots.MAX_COUNT - rs.getInt("reserved_count"),
                Slots.MAX_ITEMS - rs.getInt("reserved_items"),
                null))
        .list()
        .stream()
        .filter(o -> receptionPolicy.canApplyFor(now, o.date()))
        .map(o ->
            new DateOption(
                o.date(),
                o.remainingCount(),
                o.remainingItems(),
                calendar.applicationDeadline(o.date()).at().toInstant()))
        .toList();
  }
}
