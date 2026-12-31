package jp.kakuu.bulkywaste.domain.calendar;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BusinessCalendarTest {

  private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
  private final BusinessCalendar calendar = new BusinessCalendar(TrialHolidays.DATES);

  private static ZonedDateTime jst(int y, int m, int d, int h, int min, int s) {
    return ZonedDateTime.of(y, m, d, h, min, s, 0, JST);
  }

  @Test
  void 別紙1の締め切りの例_収集日5月7日金() {
    LocalDate collection = LocalDate.of(2027, 5, 7);

    assertThat(calendar.applicationDeadline(collection).at()).isEqualTo(jst(2027, 4, 28, 17, 0, 0));
    assertThat(calendar.changeDeadline(collection).at()).isEqualTo(jst(2027, 4, 30, 17, 0, 0));
  }

  @ParameterizedTest(name = "収集日 {0} → 申込締切 {1} 17:00・変更取消締切 {2} 17:00")
  @CsvSource({
    // 最初の収集日（4/6 火）: 4/5 月・4/2 金・4/1 木 と数える
    "2027-04-06, 2027-04-01, 2027-04-02",
    // 7/19（月・祝）と土日をまたぐ
    "2027-07-20, 2027-07-14, 2027-07-15",
    // 9/20（月・祝）と 9/23（木・祝）の両方をまたぐ
    "2027-09-24, 2027-09-17, 2027-09-21",
    // 8/11（水・祝）をまたぐ
    "2027-08-13, 2027-08-09, 2027-08-10",
    // 祝日の収集日（収集は祝日にも行う）: 7/19 月
    "2027-07-19, 2027-07-14, 2027-07-15",
  })
  void 祝日と土日をまたぐ締め切り(LocalDate collection, LocalDate applicationDay, LocalDate changeDay) {
    assertThat(calendar.applicationDeadline(collection).at())
        .isEqualTo(applicationDay.atTime(17, 0).atZone(JST));
    assertThat(calendar.changeDeadline(collection).at())
        .isEqualTo(changeDay.atTime(17, 0).atZone(JST));
  }

  @ParameterizedTest(name = "{0} は開庁日か → {1}")
  @CsvSource({
    "2027-04-28, true", // 水
    "2027-04-29, false", // 木・祝
    "2027-05-01, false", // 土
    "2027-05-02, false", // 日
    "2027-05-03, false", // 月・祝
    "2027-05-06, true", // 木
    "2027-09-23, false", // 木・祝
  })
  void 開庁日は土日祝を除く日(LocalDate date, boolean expected) {
    assertThat(calendar.isOpenDay(date)).isEqualTo(expected);
  }

  @Test
  void 一つ前の開庁日は祝日と土日を飛ばす_0日前は数えられない() {
    // 5/6（木）の 1 つ前の開庁日は、5/3〜5/5 の祝日と 5/1・5/2 の土日を飛ばして 4/30（金）
    assertThat(calendar.openDayBefore(LocalDate.of(2027, 5, 6), 1))
        .isEqualTo(LocalDate.of(2027, 4, 30));
    org.assertj.core.api.Assertions.assertThatIllegalArgumentException()
        .isThrownBy(() -> calendar.openDayBefore(LocalDate.of(2027, 5, 6), 0));
  }

  @Test
  void 締め切りの17時00分ちょうどになったら受け付けない() {
    Deadline deadline = calendar.applicationDeadline(LocalDate.of(2027, 5, 7));

    assertThat(deadline.isOpenAt(jst(2027, 4, 28, 16, 59, 59).toInstant())).isTrue();
    assertThat(deadline.isOpenAt(jst(2027, 4, 28, 16, 59, 59).plusNanos(999_999_999).toInstant()))
        .isTrue();
    assertThat(deadline.isOpenAt(jst(2027, 4, 28, 17, 0, 0).toInstant())).isFalse();
  }
}
