package jp.kakuu.bulkywaste.domain.calendar;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Set;
import jp.kakuu.bulkywaste.domain.time.JapanTime;

/** 開庁日（土日祝を除く日）の数え方と、収集日から決まる締め切り。 */
public final class BusinessCalendar {

  static final LocalTime CUTOFF = LocalTime.of(17, 0);
  static final int APPLICATION_OPEN_DAYS_BEFORE = 3;
  static final int CHANGE_OPEN_DAYS_BEFORE = 2;

  private final Set<LocalDate> holidays;

  public BusinessCalendar(Set<LocalDate> holidays) {
    this.holidays = Set.copyOf(holidays);
  }

  public boolean isOpenDay(LocalDate date) {
    DayOfWeek dow = date.getDayOfWeek();
    return dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY && !holidays.contains(date);
  }

  /** {@code date} より前に数えて {@code n} 番目の開庁日。{@code date} 自身は数えない。 */
  public LocalDate openDayBefore(LocalDate date, int n) {
    if (n < 1) {
      throw new IllegalArgumentException("n must be >= 1: " + n);
    }
    LocalDate cursor = date;
    int found = 0;
    while (found < n) {
      cursor = cursor.minusDays(1);
      if (isOpenDay(cursor)) {
        found++;
      }
    }
    return cursor;
  }

  /** 申し込みの締め切り（収集日の 3 開庁日前の 17:00）。 */
  public Deadline applicationDeadline(LocalDate collectionDate) {
    return deadline(collectionDate, APPLICATION_OPEN_DAYS_BEFORE);
  }

  /** 変更・取り消しの締め切り（収集日の 2 開庁日前の 17:00）。 */
  public Deadline changeDeadline(LocalDate collectionDate) {
    return deadline(collectionDate, CHANGE_OPEN_DAYS_BEFORE);
  }

  private Deadline deadline(LocalDate collectionDate, int openDaysBefore) {
    LocalDate day = openDayBefore(collectionDate, openDaysBefore);
    return new Deadline(ZonedDateTime.of(day, CUTOFF, JapanTime.ZONE));
  }
}
