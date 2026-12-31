package jp.kakuu.bulkywaste.web;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Set;
import jp.kakuu.bulkywaste.application.PaymentService;
import jp.kakuu.bulkywaste.infra.WebhookSignature;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 決済会社からの通知（別紙4）。届いたバイト列のまま署名を確かめ、形を確かめてから中へ渡す。
 *
 * <ul>
 *   <li>署名が無い・合わない → 401（処理しない）
 *   <li>JSON の形が崩れている・項目が足りない → 400
 *   <li>処理した・2 回目の同じ通知・知らない支払い → 200（同じ通知を送り直させない）
 *   <li>DB の障害など → 500（決済会社が送り直す。処理はトランザクションごと戻している）
 * </ul>
 */
@RestController
public class WebhookController {

  static final int MAX_BODY_BYTES = 16 * 1024;
  private static final Set<String> TYPES = Set.of("payment.succeeded", "payment.failed");

  private final WebhookSignature signature;
  private final PaymentService payments;
  private final JsonMapper json;

  public WebhookController(WebhookSignature signature, PaymentService payments, JsonMapper json) {
    this.signature = signature;
    this.payments = payments;
    this.json = json;
  }

  public record Ack(String result) {}

  @PostMapping(value = "/api/payments/webhook", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<?> receive(
      @RequestBody byte[] body,
      @RequestHeader(value = "X-Signature", required = false) String sig) {
    if (body.length > MAX_BODY_BYTES) {
      return problem(HttpStatus.CONTENT_TOO_LARGE, "本文が大きすぎます");
    }
    if (!signature.verify(body, sig)) {
      return problem(HttpStatus.UNAUTHORIZED, "署名が合いません");
    }
    PaymentService.PaymentEvent event;
    try {
      event = parse(body);
    } catch (IllegalArgumentException | JacksonException | DateTimeParseException e) {
      return problem(HttpStatus.BAD_REQUEST, "通知の形が正しくありません: " + e.getMessage());
    }
    var result = payments.handleEvent(event);
    return ResponseEntity.ok(new Ack(result.name()));
  }

  private PaymentService.PaymentEvent parse(byte[] body) {
    JsonNode node = json.readTree(body);
    if (node == null || !node.isObject()) {
      throw new IllegalArgumentException("JSON のオブジェクトではありません");
    }
    String eventId = text(node, "event_id");
    String type = text(node, "type");
    if (!TYPES.contains(type)) {
      throw new IllegalArgumentException("知らない type: " + type);
    }
    JsonNode amount = node.get("amount");
    if (amount == null
        || !amount.isIntegralNumber()
        || !amount.canConvertToInt()
        || amount.asInt() <= 0) {
      throw new IllegalArgumentException("amount は正の整数（円）です");
    }
    var occurredAt = OffsetDateTime.parse(text(node, "occurred_at")).toInstant();
    return new PaymentService.PaymentEvent(
        eventId,
        type,
        text(node, "payment_id"),
        text(node, "order_id"),
        amount.asInt(),
        occurredAt,
        new String(body, StandardCharsets.UTF_8));
  }

  private static String text(JsonNode node, String field) {
    JsonNode v = node.get(field);
    if (v == null
        || !v.isString()
        || v.asString().isBlank()
        || v.asString().length() > 200
        || RejectNulCharacters.hasNul(v.asString())) {
      throw new IllegalArgumentException(field + " がありません");
    }
    return v.asString();
  }

  private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String detail) {
    return ResponseEntity.status(status).body(ProblemDetail.forStatusAndDetail(status, detail));
  }
}
