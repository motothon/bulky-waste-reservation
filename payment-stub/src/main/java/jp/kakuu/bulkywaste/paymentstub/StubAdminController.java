package jp.kakuu.bulkywaste.paymentstub;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 試験から決済会社の振る舞いを選ぶための管理 API と、手動確認用の支払い画面。 */
@RestController
public class StubAdminController {

  public enum Outcome {
    succeeded,
    failed
  }

  public record CompleteRequest(
      @NotNull Outcome outcome,
      @Min(1) @Max(2) Integer deliveries,
      @Min(0) Long delayMs,
      String occurredAt) {}

  public record CompleteResponse(
      String paymentId, PaymentStore.Status status, String eventId, String occurredAt) {}

  public record RefundBehaviorRequest(
      @NotNull PaymentStore.RefundMode mode, @Min(1) Integer count) {}

  public record ConfigRequest(@NotBlank String webhookUrl) {}

  public record ConfigResponse(String webhookUrl) {}

  private static final ZoneId JST = ZoneId.of("Asia/Tokyo");

  private final PaymentStore store;
  private final WebhookNotifier notifier;

  public StubAdminController(PaymentStore store, WebhookNotifier notifier) {
    this.store = store;
    this.notifier = notifier;
  }

  @PostMapping("/_stub/payments/{paymentId}/complete")
  public CompleteResponse complete(
      @PathVariable String paymentId, @Valid @RequestBody CompleteRequest request) {
    var occurredAt = occurredAt(request.occurredAt());
    var payment = store.complete(paymentId, PaymentStore.Status.valueOf(request.outcome().name()));
    var notification =
        notifier.notifyCompleted(
            payment,
            Objects.requireNonNullElse(request.deliveries(), 1),
            Duration.ofMillis(Objects.requireNonNullElse(request.delayMs(), 0L)),
            occurredAt);
    return new CompleteResponse(
        paymentId, payment.status(), notification.eventId(), notification.occurredAt());
  }

  @PostMapping("/_stub/refund-behavior")
  public RefundBehaviorRequest refundBehavior(@Valid @RequestBody RefundBehaviorRequest request) {
    int count = Objects.requireNonNullElse(request.count(), 1);
    store.setRefundMode(request.mode(), count);
    return new RefundBehaviorRequest(request.mode(), count);
  }

  @GetMapping("/_stub/deliveries")
  public List<WebhookNotifier.Delivery> deliveries() {
    return notifier.deliveries();
  }

  @GetMapping("/_stub/deliveries/{seq}/body")
  public ResponseEntity<byte[]> deliveryBody(@PathVariable long seq) {
    var delivery =
        notifier.deliveries().stream()
            .filter(d -> d.seq() == seq)
            .findFirst()
            .orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "delivery not found"));
    return ResponseEntity.ok()
        .contentType(new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8))
        .body(delivery.body().getBytes(StandardCharsets.UTF_8));
  }

  @DeleteMapping("/_stub/deliveries")
  public ResponseEntity<Void> clearDeliveries() {
    notifier.clearDeliveries();
    return ResponseEntity.noContent().build();
  }

  @PutMapping("/_stub/config")
  public ConfigResponse config(@Valid @RequestBody ConfigRequest request) {
    notifier.setWebhookUrl(request.webhookUrl());
    return new ConfigResponse(notifier.webhookUrl());
  }

  @GetMapping(value = "/pay/{paymentId}", produces = MediaType.TEXT_HTML_VALUE)
  public String payPage(@PathVariable String paymentId) {
    var payment = store.get(paymentId);
    return """
    <!doctype html>
    <html lang="ja"><head><meta charset="utf-8"><title>支払い（試験用）</title></head>
    <body>
    <h1>支払い（試験用の決済画面）</h1>
    <p>注文 %s / %d 円</p>
    <form method="post" action="/pay/%s"><input type="hidden" name="outcome" value="succeeded">
    <button type="submit">支払う（成功）</button></form>
    <form method="post" action="/pay/%s"><input type="hidden" name="outcome" value="failed">
    <button type="submit">支払う（失敗）</button></form>
    </body></html>
    """
        .formatted(
            escape(payment.orderId()), payment.amount(), payment.paymentId(), payment.paymentId());
  }

  @PostMapping(value = "/pay/{paymentId}", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
  public ResponseEntity<Void> pay(@PathVariable String paymentId, @RequestParam Outcome outcome) {
    var payment = store.complete(paymentId, PaymentStore.Status.valueOf(outcome.name()));
    notifier.notifyCompleted(payment, 1, Duration.ZERO, occurredAt(null));
    return ResponseEntity.status(HttpStatus.SEE_OTHER)
        .location(URI.create(payment.returnUrl()))
        .build();
  }

  private static String occurredAt(String override) {
    if (override == null) {
      return OffsetDateTime.now(JST)
          .truncatedTo(ChronoUnit.SECONDS)
          .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }
    try {
      OffsetDateTime.parse(override);
      return override;
    } catch (DateTimeParseException e) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "occurred_at must be ISO-8601 with offset");
    }
  }

  private static String escape(String s) {
    return s.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;");
  }
}
