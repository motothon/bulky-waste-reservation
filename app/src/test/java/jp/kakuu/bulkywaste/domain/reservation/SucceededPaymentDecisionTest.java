package jp.kakuu.bulkywaste.domain.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 支払い済みと分かった入金を、申し込みのどの遷移にするか（Q-1・Q-3・Q-4）。 */
class SucceededPaymentDecisionTest {

  @ParameterizedTest(name = "{0} 有効={1} 締切前={2} → {3}")
  @CsvSource({
    "AWAITING_PAYMENT, true,  true,  Confirm",
    "AWAITING_PAYMENT, true,  false, CancelAndRefund:DEADLINE:AFTER_DEADLINE",
    "HOLD_EXPIRED,     true,  true,  ConfirmIfSlotAvailable",
    "HOLD_EXPIRED,     true,  false, CancelAndRefund:DEADLINE:AFTER_DEADLINE",
    "CONFIRMED,        true,  true,  RefundOnly:SUPERSEDED_PAYMENT",
    "CANCELLED,        true,  true,  RefundOnly:LATE_PAYMENT",
    "CANCELLED,        true,  false, RefundOnly:LATE_PAYMENT",
    "AWAITING_PAYMENT, false, true,  RefundOnly:SUPERSEDED_PAYMENT",
    "HOLD_EXPIRED,     false, true,  RefundOnly:SUPERSEDED_PAYMENT",
    "CONFIRMED,        false, true,  RefundOnly:SUPERSEDED_PAYMENT",
    "CANCELLED,        false, false, RefundOnly:SUPERSEDED_PAYMENT",
  })
  void 状態と支払いと締め切りの組み合わせごとに決まる(
      ReservationStatus status, boolean current, boolean open, String expected) {
    var d = SucceededPaymentDecision.decide(status, current, open);
    String actual =
        switch (d) {
          case SucceededPaymentDecision.Confirm c -> "Confirm";
          case SucceededPaymentDecision.ConfirmIfSlotAvailable c -> "ConfirmIfSlotAvailable";
          case SucceededPaymentDecision.CancelAndRefund c ->
              "CancelAndRefund:" + c.cancelReason() + ":" + c.refundReason();
          case SucceededPaymentDecision.RefundOnly c -> "RefundOnly:" + c.refundReason();
        };
    assertThat(actual).isEqualTo(expected);
  }
}
