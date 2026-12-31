package jp.kakuu.bulkywaste.support;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import jp.kakuu.bulkywaste.application.PaymentGateway;

/**
 * 別紙4 の決済会社の振る舞いを試験の中で起こす（支払いの成功・失敗、返金の返事が返らない（済む・済まない）、支払額を超える返金の 422）。
 *
 * <p>本物の HTTP の形（JSON・タイムアウト）は {@code PaymentGatewayClientTest}（WireMock）と {@code
 * PaymentStubContractTest} で確かめる。
 */
public final class FakePaymentGateway implements PaymentGateway {

  public enum RefundBehavior {
    NORMAL,
    NO_RESPONSE_APPLIED,
    NO_RESPONSE_NOT_APPLIED,
    UNAVAILABLE_ON_CREATE
  }

  public record Payment(String paymentId, String orderId, int amount, String returnUrl) {}

  public record RefundCall(String paymentId, int amount, String requestId) {}

  private final Map<String, Payment> payments = new HashMap<>();
  private final Map<String, ProviderStatus> statuses = new HashMap<>();
  private final Map<String, Integer> refunded = new HashMap<>();
  private final Map<String, String> refundIdsByRequest = new HashMap<>();
  private final Deque<RefundBehavior> behaviors = new ArrayDeque<>();
  private final List<RefundCall> refundCalls = new ArrayList<>();
  private boolean createUnavailable;
  private boolean getUnavailable;
  private int seq;

  public synchronized void reset() {
    payments.clear();
    statuses.clear();
    refunded.clear();
    refundIdsByRequest.clear();
    behaviors.clear();
    refundCalls.clear();
    createUnavailable = false;
    getUnavailable = false;
  }

  @Override
  public synchronized CreatedPayment createPayment(
      String orderId, int amountYen, String returnUrl) {
    if (createUnavailable) {
      throw new GatewayUnavailable("試験: 決済会社に届かない", null);
    }
    String id = "pay_test_" + (++seq);
    payments.put(id, new Payment(id, orderId, amountYen, returnUrl));
    statuses.put(id, ProviderStatus.PENDING);
    refunded.put(id, 0);
    return new CreatedPayment(id, "http://payment.test/pay/" + id);
  }

  @Override
  public synchronized PaymentState getPayment(String paymentId) {
    if (getUnavailable) {
      throw new GatewayUnavailable("試験: 照会できない", null);
    }
    var p = payments.get(paymentId);
    if (p == null) {
      throw new GatewayUnavailable("試験: 知らない支払い", null);
    }
    return new PaymentState(statuses.get(paymentId), p.amount(), refunded.get(paymentId));
  }

  @Override
  public synchronized RefundOutcome refund(String paymentId, int amountYen, String requestId) {
    refundCalls.add(new RefundCall(paymentId, amountYen, requestId));
    RefundBehavior behavior = behaviors.isEmpty() ? RefundBehavior.NORMAL : behaviors.poll();
    if (behavior == RefundBehavior.NO_RESPONSE_NOT_APPLIED) {
      return new RefundOutcome.Unknown("試験: 返事が返らない（返金されていない）");
    }
    String existing = refundIdsByRequest.get(requestId);
    if (existing == null) {
      var p = payments.get(paymentId);
      if (p == null || statuses.get(paymentId) != ProviderStatus.SUCCEEDED) {
        return new RefundOutcome.Rejected(422, "payment is not succeeded");
      }
      if (amountYen > p.amount() - refunded.get(paymentId)) {
        return new RefundOutcome.Rejected(422, "refund exceeds paid amount");
      }
      refunded.merge(paymentId, amountYen, Integer::sum);
      existing = "re_test_" + (++seq);
      refundIdsByRequest.put(requestId, existing);
    }
    if (behavior == RefundBehavior.NO_RESPONSE_APPLIED) {
      return new RefundOutcome.Unknown("試験: 返事が返らない（返金は済んだ）");
    }
    return new RefundOutcome.Succeeded(existing);
  }

  /** 住民が決済会社の画面で払った（通知はまだ）。 */
  public synchronized void complete(String paymentId, ProviderStatus outcome) {
    statuses.put(paymentId, outcome);
  }

  public synchronized void nextRefunds(RefundBehavior... list) {
    behaviors.addAll(List.of(list));
  }

  public synchronized void createUnavailable(boolean value) {
    createUnavailable = value;
  }

  public synchronized void getUnavailable(boolean value) {
    getUnavailable = value;
  }

  public synchronized Payment payment(String paymentId) {
    return payments.get(paymentId);
  }

  public synchronized List<Payment> payments() {
    return List.copyOf(payments.values());
  }

  public synchronized int refundedAmount(String paymentId) {
    return refunded.getOrDefault(paymentId, 0);
  }

  public synchronized List<RefundCall> refundCalls() {
    return List.copyOf(refundCalls);
  }
}
