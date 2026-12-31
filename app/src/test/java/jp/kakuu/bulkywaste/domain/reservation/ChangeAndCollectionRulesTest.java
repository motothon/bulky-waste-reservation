package jp.kakuu.bulkywaste.domain.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import jp.kakuu.bulkywaste.domain.calendar.BusinessCalendar;
import jp.kakuu.bulkywaste.domain.calendar.ReceptionPolicy;
import jp.kakuu.bulkywaste.domain.calendar.TrialHolidays;
import jp.kakuu.bulkywaste.domain.time.JapanTime;
import org.junit.jupiter.api.Test;

/** 変更と取り消しの締め切り（依頼書 3.2・4.3）と、業者の結果の登録（3.5、U-13）。 */
class ChangeAndCollectionRulesTest {

  static final LocalDate MAY_7 = LocalDate.of(2027, 5, 7);
  final BusinessCalendar calendar = new BusinessCalendar(TrialHolidays.DATES);
  final ChangeRules rules = new ChangeRules(calendar, new ReceptionPolicy(calendar));

  static Instant jst(String t) {
    return LocalDateTime.parse(t).atZone(JapanTime.ZONE).toInstant();
  }

  @Test
  void 収集日5月7日の変更と取り消しは4月30日17時ちょうどで締め切る() {
    rules.requireChangeable(ReservationStatus.CONFIRMED, MAY_7, jst("2027-04-30T16:59:59"));
    assertThatThrownBy(() ->
            rules.requireChangeable(ReservationStatus.CONFIRMED, MAY_7, jst("2027-04-30T17:00:00")))
        .isInstanceOfSatisfying(
            RuleViolation.class,
            e -> assertThat(e.kind()).isEqualTo(RuleViolation.Kind.CHANGE_DEADLINE_PASSED));
  }

  @Test
  void 収集日5月7日の申し込みは4月28日17時ちょうどで締め切る() {
    assertThat(rules.applicationOpen(MAY_7, jst("2027-04-28T16:59:59"))).isTrue();
    assertThat(rules.applicationOpen(MAY_7, jst("2027-04-28T17:00:00"))).isFalse();
  }

  @Test
  void 取り消し済みと期限切れは変更できない() {
    for (var s :
        new ReservationStatus[] {ReservationStatus.CANCELLED, ReservationStatus.HOLD_EXPIRED}) {
      assertThatThrownBy(() -> rules.requireChangeable(s, MAY_7, jst("2027-04-20T10:00:00")))
          .isInstanceOfSatisfying(
              RuleViolation.class,
              e -> assertThat(e.kind()).isEqualTo(RuleViolation.Kind.NOT_CHANGEABLE));
    }
  }

  @Test
  void 新しい収集日は同じ日では受けず_受付期間の外は受けない() {
    assertThatThrownBy(
            () -> rules.requireNewDateSelectable(MAY_7, MAY_7, jst("2027-04-20T10:00:00")))
        .isInstanceOfSatisfying(
            RuleViolation.class, e -> assertThat(e.kind()).isEqualTo(RuleViolation.Kind.SAME_DATE));
    assertThatThrownBy(() -> rules.requireApplicable(MAY_7, jst("2027-04-01T08:59:59")))
        .isInstanceOfSatisfying(
            RuleViolation.class,
            e -> assertThat(e.kind()).isEqualTo(RuleViolation.Kind.RECEPTION_CLOSED));
    assertThatThrownBy(
            () -> rules.requireApplicable(LocalDate.of(2027, 4, 22), jst("2027-04-20T10:00:00")))
        .isInstanceOfSatisfying(
            RuleViolation.class,
            e -> assertThat(e.kind()).isEqualTo(RuleViolation.Kind.DATE_NOT_SELECTABLE));
  }

  @Test
  void 業者の結果は収集日の当日24時まで登録できる() {
    CollectionRules.requireCollectionDay(MAY_7, jst("2027-05-07T00:00:00"));
    CollectionRules.requireCollectionDay(MAY_7, jst("2027-05-07T23:59:59"));
    assertThatThrownBy(
            () -> CollectionRules.requireCollectionDay(MAY_7, jst("2027-05-08T00:00:00")))
        .isInstanceOf(RuleViolation.class);
    assertThatThrownBy(
            () -> CollectionRules.requireCollectionDay(MAY_7, jst("2027-05-06T23:59:59")))
        .isInstanceOf(RuleViolation.class);
  }

  @Test
  void 業者のリストは今日から7日目まで() {
    assertThat(CollectionRules.listFrom(jst("2027-05-07T23:59:59"))).isEqualTo(MAY_7);
    assertThat(CollectionRules.listTo(jst("2027-05-07T00:00:00")))
        .isEqualTo(LocalDate.of(2027, 5, 14));
  }
}
