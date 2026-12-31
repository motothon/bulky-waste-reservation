package jp.kakuu.bulkywaste.domain.settlement;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import jp.kakuu.bulkywaste.domain.time.JapanTime;
import org.junit.jupiter.api.Test;

/** 夜の集計を作る日（依頼書 5.2）。 */
class SettlementScheduleTest {

  static java.time.Instant jst(String t) {
    return LocalDateTime.parse(t).atZone(JapanTime.ZONE).toInstant();
  }

  @Test
  void 一時より前は一昨日まで_一時からは昨日まで() {
    assertThat(SettlementSchedule.latestClosedDay(jst("2027-05-02T00:59:59")))
        .isEqualTo(LocalDate.of(2027, 4, 30));
    assertThat(SettlementSchedule.latestClosedDay(jst("2027-05-02T01:00:00")))
        .isEqualTo(LocalDate.of(2027, 5, 1));
  }

  @Test
  void 試行の初日より前の日は作らない() {
    assertThat(SettlementSchedule.closedDays(jst("2027-04-02T00:30:00"))).isEmpty();
    assertThat(SettlementSchedule.closedDays(jst("2027-04-02T01:00:00")))
        .containsExactly(LocalDate.of(2027, 4, 1));
    assertThat(SettlementSchedule.closedDays(jst("2027-04-05T01:00:00"))).hasSize(4);
  }

  @Test
  void 差引額は入金額から返金額を引く() {
    assertThat(new SettlementRow(LocalDate.of(2027, 5, 1), "東", 2, 3600, 1, 400).netYen())
        .isEqualTo(3200);
  }
}
