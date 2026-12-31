package jp.kakuu.bulkywaste.application;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import jp.kakuu.bulkywaste.domain.calendar.SettlementDay;
import jp.kakuu.bulkywaste.domain.settlement.SettlementRow;
import jp.kakuu.bulkywaste.domain.settlement.SettlementSchedule;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 夜の集計と会計課へ渡す CSV（依頼書 5.2、別紙3）。
 *
 * <p>(日付, 地区) を主キーに上書きするので、同じ日を何回作っても二重にならない。入金は市が支払い済みを確かめた日時（Q-5）、返金は返金済みを確かめた日時（Q-6）で
 * 振り分け、件数は取引の数（Q-8）。入金も返金も無い地区も 0 の行を出す。
 */
@Service
public class SettlementService {

  public static final List<String> HEADER =
      List.of("日付", "地区", "入金件数", "入金額", "返金件数", "返金額", "差引額");
  private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;
  private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

  private final JdbcClient jdbc;
  private final Clock clock;
  private final AuditLog audit;

  public SettlementService(JdbcClient jdbc, Clock clock, AuditLog audit) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.audit = audit;
  }

  /** 作ってよい日のうち、まだ作っていない日を全部作る（動かなかった日の分も作る）。作った日を返す。 */
  @Transactional
  public List<LocalDate> catchUp() {
    var generated =
        jdbc.sql("SELECT DISTINCT business_date FROM daily_settlement")
            .query(LocalDate.class)
            .set();
    List<LocalDate> missing =
        SettlementSchedule.closedDays(clock.instant()).stream()
            .filter(d -> !generated.contains(d))
            .toList();
    missing.forEach(this::generate);
    return missing;
  }

  /** 1 日分を集計して上書きする。 */
  @Transactional
  public void generate(LocalDate date) {
    var day = new SettlementDay(date);
    int rows =
        jdbc.sql(
                """
                INSERT INTO daily_settlement (business_date, district_id, payment_count, payment_amount_yen,
                  refund_count, refund_amount_yen, generated_at)
                SELECT :date, d.id,
                  (SELECT count(*) FROM payment p JOIN reservation r ON r.id = p.reservation_id
                     WHERE r.district_id = d.id AND p.status = 'SUCCEEDED'
                       AND p.confirmed_at >= :from AND p.confirmed_at < :to),
                  (SELECT coalesce(sum(p.amount_yen), 0) FROM payment p JOIN reservation r ON r.id = p.reservation_id
                     WHERE r.district_id = d.id AND p.status = 'SUCCEEDED'
                       AND p.confirmed_at >= :from AND p.confirmed_at < :to),
                  (SELECT count(*) FROM refund f JOIN payment p ON p.id = f.payment_id
                     JOIN reservation r ON r.id = p.reservation_id
                     WHERE r.district_id = d.id AND f.status = 'SUCCEEDED'
                       AND f.completed_at >= :from AND f.completed_at < :to),
                  (SELECT coalesce(sum(f.amount_yen), 0) FROM refund f JOIN payment p ON p.id = f.payment_id
                     JOIN reservation r ON r.id = p.reservation_id
                     WHERE r.district_id = d.id AND f.status = 'SUCCEEDED'
                       AND f.completed_at >= :from AND f.completed_at < :to),
                  :now
                FROM district d
                ON CONFLICT (business_date, district_id) DO UPDATE SET
                  payment_count = EXCLUDED.payment_count, payment_amount_yen = EXCLUDED.payment_amount_yen,
                  refund_count = EXCLUDED.refund_count, refund_amount_yen = EXCLUDED.refund_amount_yen,
                  generated_at = EXCLUDED.generated_at
                """)
            .param("date", date)
            .param("from", Db.ts(day.startInclusive()))
            .param("to", Db.ts(day.endExclusive()))
            .param("now", Db.ts(clock.instant()))
            .update();
    audit.record(
        Actor.SYSTEM,
        "SETTLEMENT_GENERATED",
        "SETTLEMENT",
        DATE.format(date),
        Map.of("districts", rows));
  }

  public List<SettlementRow> rows(LocalDate date) {
    return jdbc.sql(
            """
            SELECT s.*, d.name FROM daily_settlement s JOIN district d ON d.id = s.district_id
            WHERE s.business_date = :date ORDER BY d.id
            """)
        .param("date", date)
        .query((rs, n) ->
            new SettlementRow(
                rs.getObject("business_date", LocalDate.class),
                rs.getString("name"),
                rs.getInt("payment_count"),
                rs.getLong("payment_amount_yen"),
                rs.getInt("refund_count"),
                rs.getLong("refund_amount_yen")))
        .list();
  }

  public List<LocalDate> generatedDates() {
    return jdbc.sql(
            "SELECT DISTINCT business_date FROM daily_settlement ORDER BY business_date DESC")
        .query(LocalDate.class)
        .list();
  }

  /** 別紙3 の CSV。UTF-8（BOM 付き）・CRLF（PR #1 の【要判断】2 の暫定）。 */
  public static byte[] csv(List<SettlementRow> rows) {
    var out = new StringBuilder();
    try (var printer =
        new CSVPrinter(out, CSVFormat.DEFAULT.builder().setRecordSeparator("\r\n").get())) {
      printer.printRecord(HEADER);
      for (SettlementRow r : rows) {
        printer.printRecord(
            DATE.format(r.date()),
            r.districtName(),
            r.paymentCount(),
            r.paymentYen(),
            r.refundCount(),
            r.refundYen(),
            r.netYen());
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    byte[] body = out.toString().getBytes(StandardCharsets.UTF_8);
    byte[] withBom = new byte[BOM.length + body.length];
    System.arraycopy(BOM, 0, withBom, 0, BOM.length);
    System.arraycopy(body, 0, withBom, BOM.length, body.length);
    return withBom;
  }
}
