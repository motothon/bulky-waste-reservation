package jp.kakuu.bulkywaste.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import jp.kakuu.bulkywaste.config.ClockProperties.Mode;
import org.junit.jupiter.api.Test;

class ClockConfigTest {

  private static final OffsetDateTime START =
      OffsetDateTime.of(2027, 4, 28, 16, 59, 0, 0, ZoneOffset.ofHours(9));
  private final Clock fakeSystem =
      Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneId.of("Asia/Tokyo"));

  @Test
  void 指定が無ければ本物の時計() {
    assertThat(ClockConfig.create(new ClockProperties(null, null), fakeSystem).instant())
        .isEqualTo(fakeSystem.instant());
  }

  @Test
  void FIXEDは指定した日時で止まる() {
    Clock clock = ClockConfig.create(new ClockProperties(START, Mode.FIXED), fakeSystem);

    assertThat(clock.instant()).isEqualTo(START.toInstant());
    assertThat(clock.getZone()).isEqualTo(ZoneId.of("Asia/Tokyo"));
  }

  @Test
  void TICKINGは指定した日時から本物の時計と同じ速さで進む() {
    Clock system = Clock.system(ZoneId.of("Asia/Tokyo"));
    Clock clock = ClockConfig.create(new ClockProperties(START, Mode.TICKING), system);

    Instant first = clock.instant();
    assertThat(first).isBetween(START.toInstant(), START.toInstant().plusSeconds(5));
    assertThat(clock.instant()).isAfterOrEqualTo(first);
  }
}
