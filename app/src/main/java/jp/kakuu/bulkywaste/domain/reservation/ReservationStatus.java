package jp.kakuu.bulkywaste.domain.reservation;

/**
 * 申し込みの状態。枠を押さえるのは支払い待ちと確定だけ（依頼書 4.1）。
 *
 * <pre>
 * AWAITING_PAYMENT --支払い済み--> CONFIRMED
 * AWAITING_PAYMENT --30 分過ぎ--> HOLD_EXPIRED --遅れた入金で枠あり--> CONFIRMED
 * AWAITING_PAYMENT / CONFIRMED --取り消し・締め切り--> CANCELLED
 * HOLD_EXPIRED --遅れた入金で枠なし・締め切り後--> CANCELLED
 * </pre>
 */
public enum ReservationStatus {
  AWAITING_PAYMENT("支払い待ち", true),
  HOLD_EXPIRED("支払い期限切れ", false),
  CONFIRMED("確定", true),
  CANCELLED("取り消し", false);

  private final String label;
  private final boolean holdsSlot;

  ReservationStatus(String label, boolean holdsSlot) {
    this.label = label;
    this.holdsSlot = holdsSlot;
  }

  public String label() {
    return label;
  }

  /** この状態の申し込みは枠（件数と個数）を使っている。 */
  public boolean holdsSlot() {
    return holdsSlot;
  }

  /** 品目を減らす・収集日を変える・取り消すができる状態（依頼書 3.2）。 */
  public boolean isChangeable() {
    return holdsSlot;
  }
}
