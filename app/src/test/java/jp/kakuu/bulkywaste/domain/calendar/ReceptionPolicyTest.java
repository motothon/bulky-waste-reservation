package jp.kakuu.bulkywaste.domain.calendar;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

class ReceptionPolicyTest {

  private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
  private final ReceptionPolicy policy =
      new ReceptionPolicy(new BusinessCalendar(TrialHolidays.DATES));

  private static Instant jst(int y, int m, int d, int h, int min, int s) {
    return ZonedDateTime.of(y, m, d, h, min, s, 0, JST).toInstant();
  }

  @Test
  void 今日から60日目を含み61日目を含まない() {
    Instant now = jst(2027, 5, 10, 10, 0, 0);

    assertThat(policy.isWithinHorizon(now, LocalDate.of(2027, 7, 9))).isTrue(); // 60 日目
    assertThat(policy.isWithinHorizon(now, LocalDate.of(2027, 7, 10))).isFalse(); // 61 日目
  }

  @Test
  void 受付開始の4月1日9時の直前は受け付けず直後は受け付ける() {
    assertThat(policy.acceptsNewApplicationsAt(jst(2027, 4, 1, 8, 59, 59))).isFalse();
    assertThat(policy.acceptsNewApplicationsAt(jst(2027, 4, 1, 9, 0, 0))).isTrue();

    // 最初の収集日 4/6（火）の申込締切は 4/1 17:00
    LocalDate firstCollection = LocalDate.of(2027, 4, 6);
    assertThat(policy.canApplyFor(jst(2027, 4, 1, 8, 59, 59), firstCollection)).isFalse();
    assertThat(policy.canApplyFor(jst(2027, 4, 1, 9, 0, 0), firstCollection)).isTrue();
  }

  @Test
  void 収集日は9月30日まで受け付け10月1日は受け付けない() {
    Instant now = jst(2027, 9, 1, 10, 0, 0);

    assertThat(policy.canApplyFor(now, LocalDate.of(2027, 9, 30))).isTrue();
    assertThat(policy.canApplyFor(now, LocalDate.of(2027, 10, 1))).isFalse();
  }

  @Test
  void 十月一日以降は新しい申し込みを止める() {
    assertThat(policy.acceptsNewApplicationsAt(jst(2027, 9, 30, 23, 59, 59))).isTrue();
    assertThat(policy.acceptsNewApplicationsAt(jst(2027, 10, 1, 0, 0, 0))).isFalse();
  }

  @Test
  void 申込締切を過ぎた収集日は選べない() {
    LocalDate collection = LocalDate.of(2027, 5, 7);

    assertThat(policy.canApplyFor(jst(2027, 4, 28, 16, 59, 59), collection)).isTrue();
    assertThat(policy.canApplyFor(jst(2027, 4, 28, 17, 0, 0), collection)).isFalse();
  }

  @Test
  void 日付の境界は日本時間で数える() {
    // 2027-05-10 00:30 JST は UTC ではまだ 5/9。日本時間の 5/10 から 60 日目は 7/9
    Instant justAfterMidnightJst = jst(2027, 5, 10, 0, 30, 0);

    assertThat(policy.isWithinHorizon(justAfterMidnightJst, LocalDate.of(2027, 7, 9))).isTrue();
    assertThat(policy.isWithinHorizon(justAfterMidnightJst, LocalDate.of(2027, 7, 10))).isFalse();
    assertThat(policy.isWithinHorizon(justAfterMidnightJst, LocalDate.of(2027, 5, 9))).isFalse();
  }
}
