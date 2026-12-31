package jp.kakuu.bulkywaste.paymentstub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 別紙4 の決済会社の動きを、HTTP で観測できる結果だけで確かめる。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "stub.webhook-secret=" + PaymentStubContractTest.SECRET,
      "stub.webhook-url=http://127.0.0.1:1/unused",
      "stub.public-base-url=http://stub.example",
      "stub.retry-initial-delay=100ms",
      "stub.max-attempts=5",
      "stub.refund-hang=1500ms"
    })
class PaymentStubContractTest {

  static final String SECRET = "test-only-dummy-secret";
  static final Duration WAIT = Duration.ofSeconds(10);
  static final JsonMapper JSON = JsonMapper.builder().build();

  record Received(Instant at, byte[] body, String signature, String contentType) {
    JsonNode json() {
      return JSON.readTree(body);
    }
  }

  record Response(int status, String body) {
    JsonNode json() {
      return JSON.readTree(body);
    }
  }

  static HttpServer sink;
  static final List<Received> received = new CopyOnWriteArrayList<>();
  static final Queue<Integer> scriptedStatuses = new ConcurrentLinkedQueue<>();

  @LocalServerPort int port;
  final HttpClient http = HttpClient.newHttpClient();

  @BeforeAll
  static void startSink() throws Exception {
    sink = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    sink.createContext(
        "/webhook",
        exchange -> {
          byte[] body = exchange.getRequestBody().readAllBytes();
          received.add(
              new Received(
                  Instant.now(),
                  body,
                  exchange.getRequestHeaders().getFirst("X-Signature"),
                  exchange.getRequestHeaders().getFirst("Content-Type")));
          Integer status = scriptedStatuses.poll();
          exchange.sendResponseHeaders(status == null ? 200 : status, -1);
          exchange.close();
        });
    sink.start();
  }

  @AfterAll
  static void stopSink() {
    sink.stop(0);
  }

  @BeforeEach
  void pointStubAtSink() throws Exception {
    scriptedStatuses.clear();
    var url = "http://127.0.0.1:" + sink.getAddress().getPort() + "/webhook";
    assertThat(send("PUT", "/_stub/config", "{\"webhook_url\":\"" + url + "\"}").status())
        .isEqualTo(200);
    assertThat(send("POST", "/_stub/refund-behavior", "{\"mode\":\"normal\"}").status())
        .isEqualTo(200);
  }

  @Test
  void 支払いを始めると201でpayment_idとpay_urlが返り_調べるとpendingで金額が見える() throws Exception {
    var created =
        send(
            "POST",
            "/payments",
            """
            {"order_id":"ORD-1","amount":3000,"return_url":"http://city.example/return"}
            """);

    assertThat(created.status()).isEqualTo(201);
    var paymentId = created.json().get("payment_id").asString();
    assertThat(paymentId).isNotBlank();
    assertThat(created.json().get("pay_url").asString())
        .isEqualTo("http://stub.example/pay/" + paymentId);

    var got = send("GET", "/payments/" + paymentId, null);
    assertThat(got.status()).isEqualTo(200);
    assertThat(got.json().get("payment_id").asString()).isEqualTo(paymentId);
    assertThat(got.json().get("status").asString()).isEqualTo("pending");
    assertThat(got.json().get("amount").asLong()).isEqualTo(3000);
    assertThat(got.json().get("refunded_amount").asLong()).isZero();

    assertThat(send("GET", "/payments/pay_unknown", null).status()).isEqualTo(404);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"amount\":3000,\"return_url\":\"http://r\"}",
        "{\"order_id\":\" \",\"amount\":3000,\"return_url\":\"http://r\"}",
        "{\"order_id\":\"o\",\"amount\":0,\"return_url\":\"http://r\"}",
        "{\"order_id\":\"o\",\"amount\":\"abc\",\"return_url\":\"http://r\"}",
        "{\"order_id\":\"o\",\"amount\":3000}",
        "{\"order_id\":\"o\",\"amount\":1.9,\"return_url\":\"http://r\"}",
        "{\"order_id\":\"o\",\"amount\":3000,\"return_url\":\"not a url\"}",
        "{not json"
      })
  void 支払いを始める本文が不正なら400(String body) throws Exception {
    var response = send("POST", "/payments", body);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.json().get("status").asInt()).isEqualTo(400);
  }

  @Test
  void 成功の通知は6項目だけを持ち_X_Signatureは本文のHMAC_SHA256の16進数() throws Exception {
    var paymentId = createPayment("ORD-S", 4500);

    var completed =
        send(
            "POST",
            "/_stub/payments/" + paymentId + "/complete",
            """
            {"outcome":"succeeded","occurred_at":"2027-01-10T09:30:00+09:00"}
            """);
    assertThat(completed.status()).isEqualTo(200);

    var notification = awaitNotifications(paymentId, 1).getFirst();
    var json = notification.json();
    assertThat(json.properties().stream().map(Map.Entry::getKey).collect(Collectors.toSet()))
        .containsExactlyInAnyOrder(
            "event_id", "type", "payment_id", "order_id", "amount", "occurred_at");
    assertThat(json.get("event_id").asString()).isNotBlank();
    assertThat(json.get("type").asString()).isEqualTo("payment.succeeded");
    assertThat(json.get("payment_id").asString()).isEqualTo(paymentId);
    assertThat(json.get("order_id").asString()).isEqualTo("ORD-S");
    assertThat(json.get("amount").asLong()).isEqualTo(4500);
    assertThat(OffsetDateTime.parse(json.get("occurred_at").asString()))
        .isEqualTo(OffsetDateTime.parse("2027-01-10T09:30:00+09:00"));
    assertThat(notification.contentType()).startsWith("application/json");
    assertThat(notification.signature()).isEqualTo(hmacHex(notification.body()));
    assertThat(statusOf(paymentId)).isEqualTo("succeeded");
  }

  @Test
  void 失敗の通知はpayment_failedで_支払いはfailedになる() throws Exception {
    var paymentId = createPayment("ORD-F", 2000);

    complete(paymentId, "{\"outcome\":\"failed\"}");

    var json = awaitNotifications(paymentId, 1).getFirst().json();
    assertThat(json.get("type").asString()).isEqualTo("payment.failed");
    assertThat(json.get("amount").asLong()).isEqualTo(2000);
    assertThat(OffsetDateTime.parse(json.get("occurred_at").asString())).isNotNull();
    assertThat(statusOf(paymentId)).isEqualTo("failed");
  }

  @Test
  void deliveries2なら2xxを返しても同じ本文と同じevent_idの通知が2回届く() throws Exception {
    var paymentId = createPayment("ORD-D", 1000);

    complete(paymentId, "{\"outcome\":\"succeeded\",\"deliveries\":2}");

    var notifications = awaitNotifications(paymentId, 2);
    assertThat(notifications.get(1).body()).isEqualTo(notifications.get(0).body());
    assertThat(notifications.get(1).signature()).isEqualTo(notifications.get(0).signature());
    assertThat(notifications.get(1).json().get("event_id").asString())
        .isEqualTo(notifications.get(0).json().get("event_id").asString());
  }

  @Test
  void delay_msを指定すると通知はその時間が過ぎてから届く() throws Exception {
    var paymentId = createPayment("ORD-L", 1000);
    var requestedAt = Instant.now();

    complete(paymentId, "{\"outcome\":\"succeeded\",\"delay_ms\":1000}");
    assertThat(notificationsFor(paymentId)).isEmpty();

    var notification = awaitNotifications(paymentId, 1).getFirst();
    assertThat(Duration.between(requestedAt, notification.at()))
        .isGreaterThanOrEqualTo(Duration.ofMillis(1000));
  }

  @Test
  void 受け手が500を返すと同じ本文と同じevent_idで再送する() throws Exception {
    var paymentId = createPayment("ORD-R", 1000);
    scriptedStatuses.add(500);

    complete(paymentId, "{\"outcome\":\"succeeded\"}");

    var notifications = awaitNotifications(paymentId, 2);
    assertThat(notifications.get(1).body()).isEqualTo(notifications.get(0).body());
    assertThat(notifications.get(1).signature()).isEqualTo(hmacHex(notifications.get(1).body()));
    var eventId = notifications.get(0).json().get("event_id").asString();
    var attempts = send("GET", "/_stub/deliveries", null).json();
    var statuses =
        attempts
            .valueStream()
            .filter(d -> d.get("event_id").asString().equals(eventId))
            .map(d -> d.get("status_code").asInt())
            .toList();
    assertThat(statuses).containsExactly(500, 200);
  }

  @Test
  void 返金するとrefund_idとsucceededが返り_返金済み額が増える() throws Exception {
    var paymentId = paidPayment(3000);

    var refund = refund(paymentId, 1000, "REQ-" + UUID.randomUUID());

    assertThat(refund.status()).isEqualTo(200);
    assertThat(refund.json().get("refund_id").asString()).isNotBlank();
    assertThat(refund.json().get("status").asString()).isEqualTo("succeeded");
    assertThat(refundedAmount(paymentId)).isEqualTo(1000);
  }

  @Test
  void 同じrequest_idで2回送ると同じrefund_idが返り_返金は1回だけ() throws Exception {
    var paymentId = paidPayment(3000);
    var requestId = "REQ-" + UUID.randomUUID();

    var first = refund(paymentId, 1000, requestId);
    var second = refund(paymentId, 1000, requestId);

    assertThat(second.status()).isEqualTo(200);
    assertThat(second.json().get("refund_id").asString())
        .isEqualTo(first.json().get("refund_id").asString());
    assertThat(refundedAmount(paymentId)).isEqualTo(1000);
    assertThat(refund(paymentId, 1500, requestId).status()).isEqualTo(409);
    assertThat(refund(paymentId, 1000, "REQ-" + UUID.randomUUID()).status()).isEqualTo(200);
    assertThat(refundedAmount(paymentId)).isEqualTo(2000);
  }

  @Test
  void 支払った金額を超える返金と_済んでいない支払いへの返金は422() throws Exception {
    var paymentId = paidPayment(3000);

    assertThat(refund(paymentId, 3001, "REQ-" + UUID.randomUUID()).status()).isEqualTo(422);
    assertThat(refund(paymentId, 2000, "REQ-" + UUID.randomUUID()).status()).isEqualTo(200);
    assertThat(refund(paymentId, 1001, "REQ-" + UUID.randomUUID()).status()).isEqualTo(422);
    assertThat(refundedAmount(paymentId)).isEqualTo(2000);
    assertThat(refund(paymentId, 1000, "REQ-" + UUID.randomUUID()).status()).isEqualTo(200);

    // 桁あふれで上限の判定をすり抜けない
    assertThat(refund(paymentId, Long.MAX_VALUE, "REQ-" + UUID.randomUUID()).status())
        .isEqualTo(422);
    assertThat(refundedAmount(paymentId)).isEqualTo(3000);

    var pending = createPayment("ORD-P", 3000);
    assertThat(refund(pending, 1, "REQ-" + UUID.randomUUID()).status()).isEqualTo(422);
    assertThat(refund("pay_unknown", 1, "REQ-" + UUID.randomUUID()).status()).isEqualTo(404);
  }

  @Test
  void 返事が返らず返金は済んでいる場合_同じrequest_idで送り直しても二重に返金されない() throws Exception {
    var paymentId = paidPayment(3000);
    var requestId = "REQ-" + UUID.randomUUID();
    send("POST", "/_stub/refund-behavior", "{\"mode\":\"no_response_applied\",\"count\":1}");

    assertThatThrownBy(() -> refundWithReadTimeout(paymentId, 1000, requestId))
        .isInstanceOf(HttpTimeoutException.class);
    assertThat(refundedAmount(paymentId)).isEqualTo(1000);

    var retry = refund(paymentId, 1000, requestId);
    var again = refund(paymentId, 1000, requestId);
    assertThat(retry.status()).isEqualTo(200);
    assertThat(again.json().get("refund_id").asString())
        .isEqualTo(retry.json().get("refund_id").asString());
    assertThat(refundedAmount(paymentId)).isEqualTo(1000);
  }

  @Test
  void 返事が返らず返金も済んでいない場合_同じrequest_idで送り直すと1回だけ返金される() throws Exception {
    var paymentId = paidPayment(3000);
    var requestId = "REQ-" + UUID.randomUUID();
    send("POST", "/_stub/refund-behavior", "{\"mode\":\"no_response_not_applied\",\"count\":1}");

    assertThatThrownBy(() -> refundWithReadTimeout(paymentId, 1000, requestId))
        .isInstanceOf(HttpTimeoutException.class);
    assertThat(refundedAmount(paymentId)).isZero();

    var retry = refund(paymentId, 1000, requestId);
    assertThat(retry.status()).isEqualTo(200);
    assertThat(refundedAmount(paymentId)).isEqualTo(1000);
    assertThat(refund(paymentId, 1000, requestId).json().get("refund_id").asString())
        .isEqualTo(retry.json().get("refund_id").asString());
    assertThat(refundedAmount(paymentId)).isEqualTo(1000);
  }

  @Test
  void 通知の鍵が空なら起動に失敗する() {
    assertThatThrownBy(() ->
            new SpringApplicationBuilder(PaymentStubApplication.class)
                .run("--server.port=0", "--stub.webhook-secret=")
                .close())
        .hasStackTraceContaining("webhookSecret");
  }

  private String createPayment(String orderId, long amount) throws Exception {
    var response =
        send(
            "POST",
            "/payments",
            "{\"order_id\":\"%s\",\"amount\":%d,\"return_url\":\"http://city.example/r\"}"
                .formatted(orderId, amount));
    assertThat(response.status()).isEqualTo(201);
    return response.json().get("payment_id").asString();
  }

  private void complete(String paymentId, String body) throws Exception {
    assertThat(send("POST", "/_stub/payments/" + paymentId + "/complete", body).status())
        .isEqualTo(200);
  }

  private String paidPayment(long amount) throws Exception {
    var paymentId = createPayment("ORD-" + UUID.randomUUID(), amount);
    complete(paymentId, "{\"outcome\":\"succeeded\"}");
    return paymentId;
  }

  private Response refund(String paymentId, long amount, String requestId) throws Exception {
    return send("POST", "/refunds", refundBody(paymentId, amount, requestId));
  }

  private void refundWithReadTimeout(String paymentId, long amount, String requestId)
      throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/refunds"))
            .timeout(Duration.ofMillis(500))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(refundBody(paymentId, amount, requestId)))
            .build();
    http.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private static String refundBody(String paymentId, long amount, String requestId) {
    return "{\"payment_id\":\"%s\",\"amount\":%d,\"request_id\":\"%s\"}"
        .formatted(paymentId, amount, requestId);
  }

  private long refundedAmount(String paymentId) throws Exception {
    return send("GET", "/payments/" + paymentId, null).json().get("refunded_amount").asLong();
  }

  private String statusOf(String paymentId) throws Exception {
    return send("GET", "/payments/" + paymentId, null).json().get("status").asString();
  }

  private Response send(String method, String path, String json) throws Exception {
    var builder =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .timeout(Duration.ofSeconds(10));
    if (json == null) {
      builder.method(method, HttpRequest.BodyPublishers.noBody());
    } else {
      builder
          .header("Content-Type", "application/json")
          .method(method, HttpRequest.BodyPublishers.ofString(json));
    }
    var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    return new Response(response.statusCode(), response.body());
  }

  private static List<Received> notificationsFor(String paymentId) {
    return received.stream()
        .filter(r -> paymentId.equals(r.json().get("payment_id").asString()))
        .toList();
  }

  private static List<Received> awaitNotifications(String paymentId, int count) {
    return awaitUntil(() -> notificationsFor(paymentId), list -> list.size() >= count);
  }

  private static <T> T awaitUntil(Supplier<T> probe, Predicate<T> done) {
    var deadline = Instant.now().plus(WAIT);
    while (true) {
      var value = probe.get();
      if (done.test(value)) {
        return value;
      }
      if (Instant.now().isAfter(deadline)) {
        throw new AssertionError("timed out waiting; last value: " + value);
      }
      try {
        Thread.sleep(20);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError(e);
      }
    }
  }

  private static String hmacHex(byte[] body) throws Exception {
    var mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return HexFormat.of().formatHex(mac.doFinal(body));
  }
}
