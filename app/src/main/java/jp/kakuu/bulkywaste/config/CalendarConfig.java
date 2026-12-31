package jp.kakuu.bulkywaste.config;

import java.time.LocalDate;
import java.util.HashSet;
import jp.kakuu.bulkywaste.domain.calendar.BusinessCalendar;
import jp.kakuu.bulkywaste.domain.calendar.ReceptionPolicy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 祝日は DB の holiday 表（別紙1）を正本にする。 */
@Configuration(proxyBeanMethods = false)
public class CalendarConfig {

  @Bean
  public BusinessCalendar businessCalendar(JdbcClient jdbc) {
    var holidays =
        new HashSet<>(jdbc.sql("SELECT holiday_date FROM holiday").query(LocalDate.class).list());
    return new BusinessCalendar(holidays);
  }

  @Bean
  public ReceptionPolicy receptionPolicy(BusinessCalendar calendar) {
    return new ReceptionPolicy(calendar);
  }
}
