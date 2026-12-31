package jp.kakuu.bulkywaste.paymentstub;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** 支払いと返金の状態。件数は試験用の少量なので、店全体を 1 つの鍵で直列化する。 */
@Component
public class PaymentStore {

  public enum Status {
    pending,
    succeeded,
    failed
  }

  public enum RefundMode {
    normal,
    no_response_applied,
    no_response_not_applied
  }

  public record Payment(
      String paymentId,
      String orderId,
      long amount,
      String returnUrl,
      Status status,
      long refundedAmount) {}

  public record Refund(String refundId, String paymentId, long amount, String requestId) {}

  private final Map<String, Payment> payments = new HashMap<>();
  private final Map<String, Refund> refundsByRequestId = new HashMap<>();
  private RefundMode refundMode = RefundMode.normal;
  private int refundModeRemaining;

  public synchronized Payment create(String orderId, long amount, String returnUrl) {
    var payment =
        new Payment("pay_" + UUID.randomUUID(), orderId, amount, returnUrl, Status.pending, 0);
    payments.put(payment.paymentId(), payment);
    return payment;
  }

  public synchronized Payment get(String paymentId) {
    var payment = payments.get(paymentId);
    if (payment == null) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "payment not found: " + paymentId);
    }
    return payment;
  }

  public synchronized Payment complete(String paymentId, Status outcome) {
    var payment = get(paymentId);
    if (payment.status() != Status.pending) {
      throw new ResponseStatusException(
          HttpStatus.CONFLICT, "payment already " + payment.status() + ": " + paymentId);
    }
    var completed =
        new Payment(
            payment.paymentId(),
            payment.orderId(),
            payment.amount(),
            payment.returnUrl(),
            outcome,
            0);
    payments.put(paymentId, completed);
    return completed;
  }

  /** 同じ request_id は最初の返金をそのまま返し、二重には返金しない。 */
  public synchronized Refund refund(String paymentId, long amount, String requestId) {
    var existing = refundsByRequestId.get(requestId);
    if (existing != null) {
      if (!existing.paymentId().equals(paymentId) || existing.amount() != amount) {
        throw new ResponseStatusException(
            HttpStatus.CONFLICT, "request_id reused with different body: " + requestId);
      }
      return existing;
    }
    var payment = get(paymentId);
    if (payment.status() != Status.succeeded) {
      throw new ResponseStatusException(
          HttpStatus.UNPROCESSABLE_CONTENT, "payment is not succeeded: " + payment.status());
    }
    // 足し算は桁あふれするので、残りの額と比べる
    if (amount > payment.amount() - payment.refundedAmount()) {
      throw new ResponseStatusException(
          HttpStatus.UNPROCESSABLE_CONTENT, "refund exceeds paid amount");
    }
    var refund = new Refund("re_" + UUID.randomUUID(), paymentId, amount, requestId);
    refundsByRequestId.put(requestId, refund);
    payments.put(
        paymentId,
        new Payment(
            payment.paymentId(),
            payment.orderId(),
            payment.amount(),
            payment.returnUrl(),
            payment.status(),
            payment.refundedAmount() + amount));
    return refund;
  }

  public synchronized void setRefundMode(RefundMode mode, int count) {
    refundMode = mode;
    refundModeRemaining = count;
  }

  public synchronized RefundMode takeRefundMode() {
    if (refundModeRemaining <= 0) {
      return RefundMode.normal;
    }
    refundModeRemaining--;
    return refundMode;
  }
}
