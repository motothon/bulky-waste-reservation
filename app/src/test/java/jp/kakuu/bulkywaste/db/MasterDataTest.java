package jp.kakuu.bulkywaste.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import jp.kakuu.bulkywaste.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 初期データを、別紙1・別紙2の表から書き起こした期待値と突き合わせる。 */
@IntegrationTest
class MasterDataTest {

  @Autowired JdbcClient jdbc;

  record Row(String a, String b) {}

  private List<Row> rows(String sql) {
    return jdbc.sql(sql).query((rs, n) -> new Row(rs.getString(1), rs.getString(2))).list();
  }

  @Test
  void 地区2つと担当の業者2社_別紙1() {
    assertThat(rows("SELECT d.name, v.name FROM district d JOIN vendor v ON v.id = d.vendor_id"))
        .containsExactlyInAnyOrder(new Row("東", "架空清掃"), new Row("西", "架空環境サービス"));
    assertThat(rows("SELECT name, '' FROM vendor")).hasSize(2);
  }

  @Test
  void 町名8つと地区_別紙1() {
    assertThat(rows("SELECT t.name, d.name FROM town t JOIN district d ON d.id = t.district_id"))
        .containsExactlyInAnyOrder(
            new Row("朝日町", "東"),
            new Row("泉町", "東"),
            new Row("梅園町", "東"),
            new Row("大手町", "東"),
            new Row("川上町", "西"),
            new Row("桜台", "西"),
            new Row("杉並木町", "西"),
            new Row("高砂町", "西"));
  }

  @Test
  void 収集の曜日_東は火金_西は月木_別紙1() {
    assertThat(
            rows(
                "SELECT d.name, w.iso_day_of_week::text FROM district_collection_weekday w"
                    + " JOIN district d ON d.id = w.district_id"))
        .containsExactlyInAnyOrder(
            new Row("東", "2"), new Row("東", "5"), new Row("西", "1"), new Row("西", "4"));
  }

  @Test
  void 祝日8日_別紙1() {
    assertThat(jdbc.sql("SELECT holiday_date FROM holiday").query(LocalDate.class).list())
        .containsExactlyInAnyOrder(
            LocalDate.of(2027, 4, 29),
            LocalDate.of(2027, 5, 3),
            LocalDate.of(2027, 5, 4),
            LocalDate.of(2027, 5, 5),
            LocalDate.of(2027, 7, 19),
            LocalDate.of(2027, 8, 11),
            LocalDate.of(2027, 9, 20),
            LocalDate.of(2027, 9, 23));
  }

  @Test
  void 品目と手数料の全行_別紙2() {
    var accepted =
        jdbc.sql("SELECT name, fee_yen FROM item WHERE accepted")
            .query((rs, n) -> tuple(rs.getString(1), rs.getInt(2)))
            .list();

    assertThat(accepted)
        .containsExactlyInAnyOrder(
            tuple("いす", 400),
            tuple("座いす", 400),
            tuple("ふとん", 400),
            tuple("毛布", 400),
            tuple("電気ストーブ", 400),
            tuple("掃除機", 400),
            tuple("炊飯器", 400),
            tuple("ゴルフバッグ", 400),
            tuple("カーペット", 800),
            tuple("自転車", 800),
            tuple("テーブル（一番長い辺が1m未満）", 800),
            tuple("本棚（高さ1m未満）", 800),
            tuple("ソファ（1人用）", 800),
            tuple("テーブル（一番長い辺が1m以上）", 1200),
            tuple("本棚（高さ1m以上）", 1200),
            tuple("たんす", 1200),
            tuple("ベッドの枠", 1200),
            tuple("マットレス", 1200),
            tuple("食器棚", 2000),
            tuple("ソファ（2人以上）", 2000));
  }

  @Test
  void 受け付けない4品目は手数料なしで受け付けない印_別紙2() {
    var rejected =
        jdbc.sql("SELECT name, fee_yen, rejection_reason FROM item WHERE NOT accepted")
            .query((rs, n) -> tuple(rs.getString(1), rs.getObject(2), rs.getString(3)))
            .list();

    String reason = "法律で別の出し方が決まっているため、受け付けません";
    assertThat(rejected)
        .containsExactlyInAnyOrder(
            tuple("テレビ", null, reason),
            tuple("エアコン", null, reason),
            tuple("冷蔵庫", null, reason),
            tuple("洗濯機", null, reason));
  }

  @Test
  void 職員3人と業者2社の初期アカウント() {
    assertThat(rows("SELECT username, role FROM app_user WHERE role = 'STAFF'"))
        .extracting(Row::a)
        .containsExactlyInAnyOrder("staff01", "staff02", "staff03");
    assertThat(
            rows(
                "SELECT u.username, v.name FROM app_user u JOIN vendor v ON v.id = u.vendor_id"
                    + " WHERE u.role = 'VENDOR'"))
        .containsExactlyInAnyOrder(
            new Row("vendor-east", "架空清掃"), new Row("vendor-west", "架空環境サービス"));
  }

  @Test
  void 収集の枠は4月6日から9月30日までの地区の収集曜日にだけある() {
    Map<String, List<DayOfWeek>> weekdays =
        Map.of(
            "東", List.of(DayOfWeek.TUESDAY, DayOfWeek.FRIDAY),
            "西", List.of(DayOfWeek.MONDAY, DayOfWeek.THURSDAY));
    LocalDate first = LocalDate.of(2027, 4, 6);
    LocalDate last = LocalDate.of(2027, 9, 30);

    for (var e : weekdays.entrySet()) {
      List<LocalDate> expected =
          first
              .datesUntil(last.plusDays(1))
              .filter(d -> e.getValue().contains(d.getDayOfWeek()))
              .toList();
      List<LocalDate> actual =
          jdbc.sql(
                  "SELECT s.collection_date FROM collection_slot s"
                      + " JOIN district d ON d.id = s.district_id WHERE d.name = :n"
                      + " ORDER BY s.collection_date")
              .param("n", e.getKey())
              .query(LocalDate.class)
              .list();
      assertThat(actual).as(e.getKey()).containsExactlyElementsOf(expected);
    }
    // 端と祝日の確認: 4/6（火）が東の最初、9/30（木）が西の最後、7/19（月・祝）も西の収集日
    assertThat(slotExists("東", "2027-04-06")).isTrue();
    assertThat(slotExists("西", "2027-04-05")).isFalse();
    assertThat(slotExists("西", "2027-09-30")).isTrue();
    assertThat(slotExists("西", "2027-07-19")).isTrue();
  }

  private boolean slotExists(String district, String date) {
    return jdbc.sql(
                "SELECT count(*) FROM collection_slot s JOIN district d ON d.id = s.district_id"
                    + " WHERE d.name = :n AND s.collection_date = CAST(:d AS date)")
            .param("n", district)
            .param("d", date)
            .query(Long.class)
            .single()
        == 1;
  }
}
