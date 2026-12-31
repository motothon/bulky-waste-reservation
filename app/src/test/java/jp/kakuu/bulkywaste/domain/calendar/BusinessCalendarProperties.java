package jp.kakuu.bulkywaste.domain.calendar;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalTime;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

class BusinessCalendarProperties {

  private final BusinessCalendar calendar = new BusinessCalendar(TrialHolidays.DATES);

  @Provide
  Arbitrary<LocalDate> trialCollectionDates() {
    LocalDate first = LocalDate.of(2027, 4, 6);
    return Arbitraries.integers().between(0, 177).map(first::plusDays);
  }

  @Property
  void 締め切りは開庁日の17時で_申込締切は変更締切より前で_どちらも収集日より前(
      @ForAll("trialCollectionDates") LocalDate collection) {
    var application = calendar.applicationDeadline(collection).at();
    var change = calendar.changeDeadline(collection).at();

    assertThat(calendar.isOpenDay(application.toLocalDate())).isTrue();
    assertThat(calendar.isOpenDay(change.toLocalDate())).isTrue();
    assertThat(application.toLocalTime()).isEqualTo(LocalTime.of(17, 0));
    assertThat(application).isBefore(change);
    assertThat(change.toLocalDate()).isBefore(collection);
  }

  @Property
  void 申込締切と収集日の間には開庁日がちょうど2日ある(@ForAll("trialCollectionDates") LocalDate collection) {
    LocalDate deadlineDay = calendar.applicationDeadline(collection).at().toLocalDate();

    long openDaysBetween =
        deadlineDay.plusDays(1).datesUntil(collection).filter(calendar::isOpenDay).count();
    assertThat(openDaysBetween).isEqualTo(2);
  }
}
