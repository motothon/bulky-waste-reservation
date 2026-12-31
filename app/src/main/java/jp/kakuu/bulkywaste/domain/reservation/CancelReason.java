package jp.kakuu.bulkywaste.domain.reservation;

/** 取り消しの理由。 */
public enum CancelReason {
  RESIDENT("住民が取り消し"),
  STAFF("職員が取り消し"),
  DEADLINE("締め切りまでに未払い"),
  LATE_PAYMENT("枠を空けた後の入金（枠なし）");

  private final String label;

  CancelReason(String label) {
    this.label = label;
  }

  public String label() {
    return label;
  }
}
