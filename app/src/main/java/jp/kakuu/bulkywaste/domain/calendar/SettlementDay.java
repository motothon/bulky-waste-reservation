package jp.kakuu.bulkywaste.domain.calendar;

import java.time.Instant;
import java.time.LocalDate;
import jp.kakuu.bulkywaste.domain.time.JapanTime;

/** 夜の集計の 1 日（日本時間の 0:00 から 24:00）。範囲は [開始, 終了) の半開区間。 */
public record SettlementDay(LocalDate date) {

  public static SettlementDay containing(Instant instant) {
    return new SettlementDay(JapanTime.dateOf(instant));
  }

  public Instant startInclusive() {
    return date.atStartOfDay(JapanTime.ZONE).toInstant();
  }

  public Instant endExclusive() {
    return date.plusDays(1).atStartOfDay(JapanTime.ZONE).toInstant();
  }
}
