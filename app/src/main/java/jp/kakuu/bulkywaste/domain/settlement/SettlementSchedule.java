package jp.kakuu.bulkywaste.domain.settlement;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.List;
import jp.kakuu.bulkywaste.domain.time.JapanTime;

/**
 * 夜の集計を作る日（依頼書 5.2）。毎日 1 時に前の日（0 時〜24 時）を作る。動かなかった日は、次に動いたときに作る。
 *
 * <p>入金は市が支払い済みを確かめた日時、返金は返金済みを確かめた日時で日に振り分ける（Q-5・Q-6）。 どちらも「今」で記録するので、締まった日の数字は後から変わらない。
 */
public final class SettlementSchedule {

  /** 試行の初日。これより前の日は作らない。 */
  public static final LocalDate FIRST_DAY = LocalDate.of(2027, 4, 1);

  static final LocalTime RUN_AT = LocalTime.of(1, 0);

  private SettlementSchedule() {}

  /** 今の時点で作ってよい最後の日。1 時より前なら一昨日、1 時からは昨日。 */
  public static LocalDate latestClosedDay(Instant now) {
    ZonedDateTime local = now.atZone(JapanTime.ZONE);
    LocalDate today = local.toLocalDate();
    return local.toLocalTime().isBefore(RUN_AT) ? today.minusDays(2) : today.minusDays(1);
  }

  /** 試行の初日から、作ってよい最後の日までの全部の日。 */
  public static List<LocalDate> closedDays(Instant now) {
    LocalDate last = latestClosedDay(now);
    if (last.isBefore(FIRST_DAY)) {
      return List.of();
    }
    return FIRST_DAY.datesUntil(last.plusDays(1)).toList();
  }
}
