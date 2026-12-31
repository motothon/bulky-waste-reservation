package jp.kakuu.bulkywaste.paymentstub;

import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class WebhookNotifier {

  public record Notification(
      String eventId,
      String type,
      String paymentId,
      String orderId,
      long amount,
      String occurredAt) {}

  public record Delivery(
      long seq,
      String eventId,
      int attempt,
      String target,
      int statusCode,
      String signature,
      String body) {}

  private final JsonMapper jsonMapper;
  private final StubProperties properties;
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
  private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(4);
  private final List<Delivery> deliveries = new CopyOnWriteArrayList<>();
  private final AtomicLong seq = new AtomicLong();
  private volatile String webhookUrl;

  public WebhookNotifier(JsonMapper jsonMapper, StubProperties properties) {
    this.jsonMapper = jsonMapper;
    this.properties = properties;
    this.webhookUrl = properties.webhookUrl();
  }

  public Notification notifyCompleted(
      PaymentStore.Payment payment, int copies, Duration delay, String occurredAt) {
    var notification =
        new Notification(
            "evt_" + UUID.randomUUID(),
            "payment." + payment.status(),
            payment.paymentId(),
            payment.orderId(),
            payment.amount(),
            occurredAt);
    // 本文は 1 回だけ直列化し、再送・重複送信でも同じバイト列を送る
    byte[] body = jsonMapper.writeValueAsBytes(notification);
    String signature = sign(body);
    schedule(() -> attempt(notification.eventId(), body, signature, 1, copies), delay);
    return notification;
  }

  private void attempt(String eventId, byte[] body, String signature, int attempt, int copies) {
    String target = webhookUrl;
    int status = post(target, body, signature);
    deliveries.add(
        new Delivery(
            seq.incrementAndGet(),
            eventId,
            attempt,
            target,
            status,
            signature,
            new String(body, StandardCharsets.UTF_8)));
    if (status / 100 != 2 && attempt < properties.maxAttempts()) {
      var backoff = properties.retryInitialDelay().multipliedBy(1L << (attempt - 1));
      schedule(() -> attempt(eventId, body, signature, attempt + 1, copies), backoff);
    } else if (copies > 1) {
      schedule(() -> attempt(eventId, body, signature, 1, copies - 1), Duration.ZERO);
    }
  }

  private int post(String target, byte[] body, String signature) {
    try {
      var request =
          HttpRequest.newBuilder(URI.create(target))
              .timeout(Duration.ofSeconds(5))
              .header("Content-Type", "application/json")
              .header("X-Signature", signature)
              .POST(HttpRequest.BodyPublishers.ofByteArray(body))
              .build();
      return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return -1;
    } catch (Exception e) {
      return -1;
    }
  }

  private String sign(byte[] body) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(
          new SecretKeySpec(
              properties.webhookSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return HexFormat.of().formatHex(mac.doFinal(body));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private void schedule(Runnable task, Duration delay) {
    scheduler.schedule(task, delay.toMillis(), TimeUnit.MILLISECONDS);
  }

  public List<Delivery> deliveries() {
    return List.copyOf(deliveries);
  }

  public void clearDeliveries() {
    deliveries.clear();
  }

  public String webhookUrl() {
    return webhookUrl;
  }

  public void setWebhookUrl(String webhookUrl) {
    this.webhookUrl = webhookUrl;
  }

  @PreDestroy
  void shutdown() {
    scheduler.shutdownNow();
  }
}
