package jp.kakuu.bulkywaste.domain.reservation;

/** 返金の理由（DB の refund.reason_code と同じ値）。 */
public enum RefundReason {
  CANCELLATION("取り消し"),
  REDUCTION("品目を減らした"),
  STAFF_DISCRETION("職員の判断"),
  LATE_PAYMENT("確定できない入金"),
  SUPERSEDED_PAYMENT("古い支払い画面からの入金"),
  AFTER_DEADLINE("締め切り後の入金");

  private final String label;

  RefundReason(String label) {
    this.label = label;
  }

  public String label() {
    return label;
  }
}
