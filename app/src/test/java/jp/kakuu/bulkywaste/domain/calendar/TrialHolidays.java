package jp.kakuu.bulkywaste.domain.calendar;

import java.time.LocalDate;
import java.util.Set;

/** 別紙1の祝日（2027年4月から9月）を表から書き起こした期待値。 */
public final class TrialHolidays {

  public static final Set<LocalDate> DATES =
      Set.of(
          LocalDate.of(2027, 4, 29),
          LocalDate.of(2027, 5, 3),
          LocalDate.of(2027, 5, 4),
          LocalDate.of(2027, 5, 5),
          LocalDate.of(2027, 7, 19),
          LocalDate.of(2027, 8, 11),
          LocalDate.of(2027, 9, 20),
          LocalDate.of(2027, 9, 23));

  private TrialHolidays() {}
}
