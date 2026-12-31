package jp.kakuu.bulkywaste.domain.reservation;

/** 申し込みの決まりに合わない操作。画面の層で 4xx に写す（{@link Kind#conflict} は 409、それ以外は 422）。 */
public final class RuleViolation extends RuntimeException {

  public enum Kind {
    RECEPTION_CLOSED("いまは新しい申し込みを受け付けていません（受付は 2027 年 4 月 1 日 9 時から 9 月 30 日まで）", false),
    DATE_NOT_SELECTABLE("その収集日は選べません（今日から 60 日先までで、収集日の 3 開庁日前の 17 時までです）", false),
    SLOT_FULL("その収集日は枠がいっぱいです", true),
    ITEM_NOT_ACCEPTED("受け付けない品目が含まれています", false),
    ITEM_COUNT_OUT_OF_RANGE("品目は合わせて 1 個から 10 個までです", false),
    CHANGE_DEADLINE_PASSED("変更と取り消しの締め切り（収集日の 2 開庁日前の 17 時）を過ぎています", false),
    NOT_CHANGEABLE("この申し込みは変更・取り消しができない状態です", true),
    INVALID_REDUCTION("品目は減らすことだけができます（増やすときは別に申し込んでください）", false),
    SAME_DATE("今と同じ収集日です", false),
    PAYMENT_NOT_STARTABLE("この申し込みはいま支払いを始められません", true),
    REFUND_EXCEEDS_PAID("返金の額が、支払われた額の残りを超えています", false),
    NO_REFUNDABLE_PAYMENT("返金できる支払いがありません", true),
    NOT_COLLECTION_DAY("収集の結果は、収集日の当日にだけ登録・修正できます", false),
    NOT_COLLECTION_TARGET("確定していない申し込みには収集の結果を登録できません", true);

    private final String message;
    private final boolean conflict;

    Kind(String message, boolean conflict) {
      this.message = message;
      this.conflict = conflict;
    }

    public String message() {
      return message;
    }

    /** 今の状態とぶつかる（409）。false は入力が決まりに合わない（422）。 */
    public boolean conflict() {
      return conflict;
    }
  }

  private final Kind kind;

  public RuleViolation(Kind kind) {
    super(kind.message());
    this.kind = kind;
  }

  public Kind kind() {
    return kind;
  }
}
