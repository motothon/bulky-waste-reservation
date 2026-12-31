package jp.kakuu.bulkywaste.domain.time;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** 業務の日付境界はすべて日本時間で決める。JVM や DB の既定ゾーンには頼らない。 */
public final class JapanTime {

  public static final ZoneId ZONE = ZoneId.of("Asia/Tokyo");

  private JapanTime() {}

  public static LocalDate dateOf(Instant instant) {
    return instant.atZone(ZONE).toLocalDate();
  }
}
