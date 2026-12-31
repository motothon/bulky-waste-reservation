package jp.kakuu.bulkywaste.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import jp.kakuu.bulkywaste.domain.time.JapanTime;

/** 試験から「今」を動かす時計。 */
public final class MutableClock extends Clock {

  private volatile Instant now;

  public MutableClock(Instant now) {
    this.now = now;
  }

  /** 日本時間で指定する。例 {@code set("2027-04-28T16:59:59")}。 */
  public void set(String japanLocalDateTime) {
    now = java.time.LocalDateTime.parse(japanLocalDateTime).atZone(JapanTime.ZONE).toInstant();
  }

  public void set(Instant instant) {
    now = instant;
  }

  public void advance(Duration d) {
    now = now.plus(d);
  }

  public ZonedDateTime japanNow() {
    return now.atZone(JapanTime.ZONE);
  }

  @Override
  public ZoneId getZone() {
    return JapanTime.ZONE;
  }

  @Override
  public Clock withZone(ZoneId zone) {
    return this;
  }

  @Override
  public Instant instant() {
    return now;
  }
}
