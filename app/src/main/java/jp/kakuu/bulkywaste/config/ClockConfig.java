package jp.kakuu.bulkywaste.config;

import java.time.Clock;
import java.time.Duration;
import jp.kakuu.bulkywaste.domain.time.JapanTime;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** アプリが「今」を知る唯一の入口。ほかのコードは Clock を受け取って使う（ArchitectureTest で検査）。 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

  @Bean
  public Clock clock(ClockProperties properties) {
    return create(properties, Clock.system(JapanTime.ZONE));
  }

  static Clock create(ClockProperties properties, Clock systemClock) {
    if (properties.start() == null) {
      return systemClock;
    }
    return switch (properties.mode()) {
      case FIXED -> Clock.fixed(properties.start().toInstant(), JapanTime.ZONE);
      case TICKING ->
          Clock.offset(
              systemClock, Duration.between(systemClock.instant(), properties.start().toInstant()));
    };
  }
}
