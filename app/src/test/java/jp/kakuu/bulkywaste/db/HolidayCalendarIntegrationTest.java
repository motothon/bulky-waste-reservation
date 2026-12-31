package jp.kakuu.bulkywaste.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import jp.kakuu.bulkywaste.domain.calendar.BusinessCalendar;
import jp.kakuu.bulkywaste.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** アプリが DB の祝日から組み立てた開庁日の暦で、別紙1の締め切りの例が出ること。 */
@IntegrationTest
class HolidayCalendarIntegrationTest {

  @Autowired BusinessCalendar calendar;

  @Test
  void DBの祝日で別紙1の締め切りの例になる() {
    ZoneId jst = ZoneId.of("Asia/Tokyo");
    LocalDate collection = LocalDate.of(2027, 5, 7);

    assertThat(calendar.applicationDeadline(collection).at())
        .isEqualTo(ZonedDateTime.of(2027, 4, 28, 17, 0, 0, 0, jst));
    assertThat(calendar.changeDeadline(collection).at())
        .isEqualTo(ZonedDateTime.of(2027, 4, 30, 17, 0, 0, 0, jst));
  }
}
