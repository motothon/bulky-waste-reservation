package jp.kakuu.bulkywaste.domain.reservation;

import java.time.Instant;
import java.time.LocalDate;
import jp.kakuu.bulkywaste.domain.calendar.BusinessCalendar;
import jp.kakuu.bulkywaste.domain.calendar.ReceptionPolicy;

/** 住民・職員の変更と取り消しの決まり（依頼書 3.2・3.4）。 */
public final class ChangeRules {

  private final BusinessCalendar calendar;
  private final ReceptionPolicy receptionPolicy;

  public ChangeRules(BusinessCalendar calendar, ReceptionPolicy receptionPolicy) {
    this.calendar = calendar;
    this.receptionPolicy = receptionPolicy;
  }

  /** 品目を減らす・収集日を変える・取り消すの共通の条件。締め切りは元の収集日の 2 開庁日前の 17 時。 */
  public void requireChangeable(ReservationStatus status, LocalDate collectionDate, Instant now) {
    if (!status.isChangeable()) {
      throw new RuleViolation(RuleViolation.Kind.NOT_CHANGEABLE);
    }
    if (!calendar.changeDeadline(collectionDate).isOpenAt(now)) {
      throw new RuleViolation(RuleViolation.Kind.CHANGE_DEADLINE_PASSED);
    }
  }

  /** 新しい収集日は、新しい申し込みと同じ条件（3.1 の締め切り・60 日先・受付期間）を満たすこと。 */
  public void requireNewDateSelectable(LocalDate current, LocalDate newDate, Instant now) {
    if (current.equals(newDate)) {
      throw new RuleViolation(RuleViolation.Kind.SAME_DATE);
    }
    requireApplicable(newDate, now);
  }

  public void requireApplicable(LocalDate collectionDate, Instant now) {
    if (!receptionPolicy.acceptsNewApplicationsAt(now)) {
      throw new RuleViolation(RuleViolation.Kind.RECEPTION_CLOSED);
    }
    if (!receptionPolicy.canApplyFor(now, collectionDate)) {
      throw new RuleViolation(RuleViolation.Kind.DATE_NOT_SELECTABLE);
    }
  }

  public boolean applicationOpen(LocalDate collectionDate, Instant now) {
    return calendar.applicationDeadline(collectionDate).isOpenAt(now);
  }
}
