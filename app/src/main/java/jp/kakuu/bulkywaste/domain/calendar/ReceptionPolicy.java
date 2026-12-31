package jp.kakuu.bulkywaste.domain.calendar;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import jp.kakuu.bulkywaste.domain.time.JapanTime;

/** 試行期間中に新しい申し込みを受けられる日時と収集日（依頼書 1・3.1、Q-9・Q-10）。 */
public final class ReceptionPolicy {

  public static final Instant RECEPTION_STARTS_AT =
      ZonedDateTime.of(2027, 4, 1, 9, 0, 0, 0, JapanTime.ZONE).toInstant();
  public static final Instant RECEPTION_ENDS_AT =
      ZonedDateTime.of(2027, 10, 1, 0, 0, 0, 0, JapanTime.ZONE).toInstant();
  public static final LocalDate LAST_COLLECTION_DATE = LocalDate.of(2027, 9, 30);
  static final int HORIZON_DAYS = 60;

  private final BusinessCalendar calendar;

  public ReceptionPolicy(BusinessCalendar calendar) {
    this.calendar = calendar;
  }

  /** 4/1 9:00 から 9/30 24:00 まで。10/1 以降は新規の申し込みを止める（Q-9）。 */
  public boolean acceptsNewApplicationsAt(Instant now) {
    return !now.isBefore(RECEPTION_STARTS_AT) && now.isBefore(RECEPTION_ENDS_AT);
  }

  /** 今日から 60 日目を含み、61 日目を含まない。9/30 より後の収集日は含まない（Q-10）。 */
  public boolean isWithinHorizon(Instant now, LocalDate collectionDate) {
    LocalDate today = JapanTime.dateOf(now);
    return !collectionDate.isBefore(today)
        && !collectionDate.isAfter(today.plusDays(HORIZON_DAYS))
        && !collectionDate.isAfter(LAST_COLLECTION_DATE);
  }

  /** 新しい申し込みで、この収集日を選べるか。収集の曜日（地区ごと）は DB の枠の行で決まる。 */
  public boolean canApplyFor(Instant now, LocalDate collectionDate) {
    return acceptsNewApplicationsAt(now)
        && isWithinHorizon(now, collectionDate)
        && calendar.applicationDeadline(collectionDate).isOpenAt(now);
  }
}
