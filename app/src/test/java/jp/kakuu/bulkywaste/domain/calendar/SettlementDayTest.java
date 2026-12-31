package jp.kakuu.bulkywaste.domain.calendar;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

class SettlementDayTest {

  private static final ZoneId JST = ZoneId.of("Asia/Tokyo");

  @Test
  void 日本時間の0時ちょうどはその日に入る() {
    Instant midnight = ZonedDateTime.of(2027, 5, 1, 0, 0, 0, 0, JST).toInstant();

    assertThat(SettlementDay.containing(midnight).date()).isEqualTo(LocalDate.of(2027, 5, 1));
    assertThat(midnight).isEqualTo(Instant.parse("2027-04-30T15:00:00Z"));
  }

  @Test
  void 日本時間の23時59分59秒台は前の日に入る() {
    Instant last = ZonedDateTime.of(2027, 4, 30, 23, 59, 59, 999_999_999, JST).toInstant();

    assertThat(SettlementDay.containing(last).date()).isEqualTo(LocalDate.of(2027, 4, 30));
  }

  @Test
  void 集計の範囲は日本時間の0時から24時までの半開区間() {
    SettlementDay day = new SettlementDay(LocalDate.of(2027, 4, 30));

    assertThat(day.startInclusive()).isEqualTo(Instant.parse("2027-04-29T15:00:00Z"));
    assertThat(day.endExclusive()).isEqualTo(Instant.parse("2027-04-30T15:00:00Z"));
  }
}
