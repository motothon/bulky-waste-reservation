package jp.kakuu.bulkywaste.domain.calendar;

import java.time.Instant;
import java.time.ZonedDateTime;

/** 締め切りの時刻。この時刻ちょうどになったら受け付けない（依頼書 4.3）。 */
public record Deadline(ZonedDateTime at) {

  public boolean isOpenAt(Instant now) {
    return now.isBefore(at.toInstant());
  }
}
