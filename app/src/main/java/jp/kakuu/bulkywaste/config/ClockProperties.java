package jp.kakuu.bulkywaste.config;

import java.time.OffsetDateTime;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 今の日時の差し替え。{@code start} を入れないときは本物の時計を使う。
 *
 * @param start 起動したときの「今」（例: 2027-04-28T16:59:00+09:00）
 * @param mode {@code TICKING} は start から時間が進む。{@code FIXED} は start で止まる
 */
@ConfigurationProperties("app.clock")
public record ClockProperties(OffsetDateTime start, Mode mode) {

  public enum Mode {
    TICKING,
    FIXED
  }

  public ClockProperties {
    if (mode == null) {
      mode = Mode.TICKING;
    }
  }
}
