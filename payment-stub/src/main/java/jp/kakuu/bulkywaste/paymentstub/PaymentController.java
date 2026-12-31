package jp.kakuu.bulkywaste.paymentstub;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 別紙4 の決済会社 API。 */
@RestController
public class PaymentController {

  public record CreatePaymentRequest(
      @NotBlank String orderId,
      @NotNull @Min(1) Long amount,
      @NotBlank @Pattern(regexp = "https?://[^\\s]+") String returnUrl) {}

  public record CreatePaymentResponse(String paymentId, String payUrl) {}

  public record PaymentResponse(
      String paymentId, PaymentStore.Status status, long amount, long refundedAmount) {}

  public record RefundRequest(
      @NotBlank String paymentId, @NotNull @Min(1) Long amount, @NotBlank String requestId) {}

  public record RefundResponse(String refundId, String status) {}

  private final PaymentStore store;
  private final StubProperties properties;

  public PaymentController(PaymentStore store, StubProperties properties) {
    this.store = store;
    this.properties = properties;
  }

  @PostMapping("/payments")
  public ResponseEntity<CreatePaymentResponse> create(
      @Valid @RequestBody CreatePaymentRequest request) {
    var payment = store.create(request.orderId(), request.amount(), request.returnUrl());
    var payUrl = properties.publicBaseUrl() + "/pay/" + payment.paymentId();
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(new CreatePaymentResponse(payment.paymentId(), payUrl));
  }

  @GetMapping("/payments/{paymentId}")
  public PaymentResponse get(@PathVariable String paymentId) {
    var payment = store.get(paymentId);
    return new PaymentResponse(
        payment.paymentId(), payment.status(), payment.amount(), payment.refundedAmount());
  }

  @PostMapping("/refunds")
  public RefundResponse refund(@Valid @RequestBody RefundRequest request)
      throws InterruptedException {
    var mode = store.takeRefundMode();
    if (mode == PaymentStore.RefundMode.no_response_not_applied) {
      hangThenTimeout();
    }
    var refund = store.refund(request.paymentId(), request.amount(), request.requestId());
    if (mode == PaymentStore.RefundMode.no_response_applied) {
      hangThenTimeout();
    }
    return new RefundResponse(refund.refundId(), "succeeded");
  }

  // 返事が返らない状態を再現する。呼び出し側の読み取り待ちより長く止めてから 504 を返す
  private void hangThenTimeout() throws InterruptedException {
    Thread.sleep(properties.refundHang());
    throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "refund response withheld");
  }
}
