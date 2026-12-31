package jp.kakuu.bulkywaste.domain.reservation;

import java.time.Instant;
import java.time.LocalDate;
import jp.kakuu.bulkywaste.domain.time.JapanTime;

/** 業者の収集リストと結果の登録（依頼書 3.5、U-13）。 */
public final class CollectionRules {

  static final int LIST_DAYS_AHEAD = 7;

  private CollectionRules() {}

  /** 今日から 7 日先まで（7 日目を含む）。 */
  public static LocalDate listFrom(Instant now) {
    return JapanTime.dateOf(now);
  }

  public static LocalDate listTo(Instant now) {
    return JapanTime.dateOf(now).plusDays(LIST_DAYS_AHEAD);
  }

  /** 結果の登録と修正は、収集日の当日（日本時間の 0:00〜24:00）だけ。 */
  public static void requireCollectionDay(LocalDate collectionDate, Instant now) {
    if (!JapanTime.dateOf(now).equals(collectionDate)) {
      throw new RuleViolation(RuleViolation.Kind.NOT_COLLECTION_DAY);
    }
  }
}
