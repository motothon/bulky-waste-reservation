package jp.kakuu.bulkywaste.config;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.Map;
import jp.kakuu.bulkywaste.domain.time.JapanTime;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.stereotype.Component;

/** /actuator/info にアプリが使っている「今」を出す。日時の指定が効いているかを外から確かめるため。 */
@Component
public class ClockInfoContributor implements InfoContributor {

  private final Clock clock;
  private final ClockProperties properties;

  public ClockInfoContributor(Clock clock, ClockProperties properties) {
    this.clock = clock;
    this.properties = properties;
  }

  @Override
  public void contribute(Info.Builder builder) {
    builder.withDetail(
        "clock",
        Map.of(
            "now", ZonedDateTime.now(clock).withZoneSameInstant(JapanTime.ZONE).toString(),
            "overridden", properties.start() != null,
            "mode", properties.mode().name()));
  }
}
