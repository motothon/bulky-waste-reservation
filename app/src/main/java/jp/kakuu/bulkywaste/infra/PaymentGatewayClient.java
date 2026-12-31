package jp.kakuu.bulkywaste.infra;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.net.http.HttpClient;
import jp.kakuu.bulkywaste.application.PaymentGateway;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** 別紙4 の API を呼ぶ。返事の形はここで確かめ、中へは {@link PaymentGateway} の型だけを渡す。 */
@Component
public class PaymentGatewayClient implements PaymentGateway {

  record CreateRequest(
      @JsonProperty("order_id") String orderId,
      @JsonProperty("amount") int amount,
      @JsonProperty("return_url") String returnUrl) {}

  record CreateResponse(
      @JsonProperty("payment_id") String paymentId, @JsonProperty("pay_url") String payUrl) {}

  record GetResponse(
      @JsonProperty("status") String status,
      @JsonProperty("amount") Integer amount,
      @JsonProperty("refunded_amount") Integer refundedAmount) {}

  record RefundRequest(
      @JsonProperty("payment_id") String paymentId,
      @JsonProperty("amount") int amount,
      @JsonProperty("request_id") String requestId) {}

  record RefundResponse(
      @JsonProperty("refund_id") String refundId, @JsonProperty("status") String status) {}

  /** 4xx のうち、返金を断ったと言い切れない返事（408・409・425・429）。 */
  static final java.util.Set<Integer> NOT_FINAL = java.util.Set.of(408, 409, 425, 429);

  private final RestClient rest;

  public PaymentGatewayClient(RestClient.Builder builder, PaymentProperties properties) {
    var http = HttpClient.newBuilder().connectTimeout(properties.connectTimeout()).build();
    var factory = new JdkClientHttpRequestFactory(http);
    factory.setReadTimeout(properties.readTimeout());
    this.rest = builder.baseUrl(properties.baseUrl()).requestFactory(factory).build();
  }

  @Override
  public CreatedPayment createPayment(String orderId, int amountYen, String returnUrl) {
    try {
      var body =
          rest.post()
              .uri("/payments")
              .body(new CreateRequest(orderId, amountYen, returnUrl))
              .retrieve()
              .body(CreateResponse.class);
      if (body == null || isBlank(body.paymentId()) || isBlank(body.payUrl())) {
        throw new GatewayUnavailable("支払いの作成の返事が不完全です", null);
      }
      return new CreatedPayment(body.paymentId(), body.payUrl());
    } catch (RestClientException e) {
      throw new GatewayUnavailable("決済会社に支払いを作れません", e);
    }
  }

  @Override
  public PaymentState getPayment(String paymentId) {
    try {
      var body = rest.get().uri("/payments/{id}", paymentId).retrieve().body(GetResponse.class);
      if (body == null || body.status() == null || body.amount() == null) {
        throw new GatewayUnavailable("支払いの照会の返事が不完全です", null);
      }
      var status =
          switch (body.status()) {
            case "pending" -> ProviderStatus.PENDING;
            case "succeeded" -> ProviderStatus.SUCCEEDED;
            case "failed" -> ProviderStatus.FAILED;
            default -> throw new GatewayUnavailable("知らない支払いの状態: " + body.status(), null);
          };
      int refunded = body.refundedAmount() == null ? 0 : body.refundedAmount();
      return new PaymentState(status, body.amount(), refunded);
    } catch (RestClientException e) {
      throw new GatewayUnavailable("決済会社に支払いを照会できません", e);
    }
  }

  @Override
  public RefundOutcome refund(String paymentId, int amountYen, String requestId) {
    try {
      var body =
          rest.post()
              .uri("/refunds")
              .body(new RefundRequest(paymentId, amountYen, requestId))
              .retrieve()
              .body(RefundResponse.class);
      if (body == null || isBlank(body.refundId())) {
        return new RefundOutcome.Unknown("返金の返事に refund_id がありません");
      }
      if (!"succeeded".equals(body.status())) {
        return new RefundOutcome.Unknown("返金の状態が succeeded ではありません: " + body.status());
      }
      return new RefundOutcome.Succeeded(body.refundId());
    } catch (HttpClientErrorException e) {
      int status = e.getStatusCode().value();
      if (NOT_FINAL.contains(status)) {
        // 待ちきれない・処理中・混んでいる：決済会社で返金したかどうか分からない。断りにすると予約の額を戻して
        // 別の request_id で出し直せてしまい、二重に返す。同じ request_id で送り直す
        return new RefundOutcome.Unknown("HTTP " + status);
      }
      return new RefundOutcome.Rejected(status, e.getResponseBodyAsString());
    } catch (HttpServerErrorException | ResourceAccessException e) {
      return new RefundOutcome.Unknown(e.getClass().getSimpleName() + ": " + e.getMessage());
    } catch (RestClientException e) {
      return new RefundOutcome.Unknown(e.getClass().getSimpleName() + ": " + e.getMessage());
    }
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }
}
