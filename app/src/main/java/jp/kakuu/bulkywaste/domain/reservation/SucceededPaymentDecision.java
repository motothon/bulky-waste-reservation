package jp.kakuu.bulkywaste.domain.reservation;

/**
 * 支払い済みと分かった支払いを、申し込みのどの遷移にするか（Q-1・Q-3・Q-4）。
 *
 * <p>同じ通知が 2 回目に届いたときは、支払いがすでに支払い済みなので、ここまで来ない（呼ぶ側で弾く）。
 */
public sealed interface SucceededPaymentDecision {

  /** 枠を押さえたまま確定する。 */
  record Confirm() implements SucceededPaymentDecision {}

  /** 枠を空けた後の入金。枠を取り直せたら確定し、取れなければ取り消して全額を返す（Q-1）。 */
  record ConfirmIfSlotAvailable() implements SucceededPaymentDecision {}

  /** 申し込みを取り消し（押さえていれば枠を空け）、全額を返す。 */
  record CancelAndRefund(CancelReason cancelReason, RefundReason refundReason)
      implements SucceededPaymentDecision {}

  /** 申し込みはそのままで、この入金だけ全額を返す（古い支払い画面からの入金など。Q-4）。 */
  record RefundOnly(RefundReason refundReason) implements SucceededPaymentDecision {}

  /**
   * @param status 申し込みの今の状態
   * @param isCurrentPayment この支払いが申し込みの有効な（最新の）支払いか
   * @param applicationOpen 今が申し込みの締め切り（収集日の 3 開庁日前の 17 時）より前か
   */
  static SucceededPaymentDecision decide(
      ReservationStatus status, boolean isCurrentPayment, boolean applicationOpen) {
    if (!isCurrentPayment) {
      return new RefundOnly(RefundReason.SUPERSEDED_PAYMENT);
    }
    return switch (status) {
      case AWAITING_PAYMENT ->
          applicationOpen
              ? new Confirm()
              : new CancelAndRefund(CancelReason.DEADLINE, RefundReason.AFTER_DEADLINE);
      case HOLD_EXPIRED ->
          applicationOpen
              ? new ConfirmIfSlotAvailable()
              : new CancelAndRefund(CancelReason.DEADLINE, RefundReason.AFTER_DEADLINE);
      // 確定済みの申し込みの有効な支払いは、すでに支払い済み。取り消し済みへの入金は全額を返す
      case CONFIRMED -> new RefundOnly(RefundReason.SUPERSEDED_PAYMENT);
      case CANCELLED -> new RefundOnly(RefundReason.LATE_PAYMENT);
    };
  }
}
