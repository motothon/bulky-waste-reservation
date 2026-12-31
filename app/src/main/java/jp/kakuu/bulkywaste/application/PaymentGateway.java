package jp.kakuu.bulkywaste.application;

/** 決済会社（別紙4）。カード番号は市の仕組みを通らない（入力は決済会社の画面 pay_url で行う）。 */
public interface PaymentGateway {

  record CreatedPayment(String paymentId, String payUrl) {}

  enum ProviderStatus {
    PENDING,
    SUCCEEDED,
    FAILED
  }

  record PaymentState(ProviderStatus status, int amountYen, int refundedYen) {}

  sealed interface RefundOutcome {
    /** 返金済み（送り直しで、前に済んでいた返金が返ってきた場合も含む）。 */
    record Succeeded(String refundId) implements RefundOutcome {}

    /** 決済会社が断った（422 など）。同じ依頼を送り直しても通らない。 */
    record Rejected(int httpStatus, String message) implements RefundOutcome {}

    /** 返事が無い・5xx など。済んだか分からないので、同じ request_id で送り直す。 */
    record Unknown(String message) implements RefundOutcome {}
  }

  /** 決済会社に届かない・返事がおかしいとき。 */
  class GatewayUnavailable extends RuntimeException {
    public GatewayUnavailable(String message, Throwable cause) {
      super(message, cause);
    }
  }

  CreatedPayment createPayment(String orderId, int amountYen, String returnUrl);

  PaymentState getPayment(String paymentId);

  RefundOutcome refund(String paymentId, int amountYen, String requestId);
}
