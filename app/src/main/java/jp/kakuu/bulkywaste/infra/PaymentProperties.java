package jp.kakuu.bulkywaste.infra;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 決済会社との接続。
 *
 * @param baseUrl 決済会社の API（compose では payment-stub）
 * @param webhookSecret 通知の署名（HMAC-SHA256）の鍵。既定値は置かない
 * @param connectTimeout つなぐまでの待ち
 * @param readTimeout 返事の待ち。返金の「返事が返らない」はこの時間で打ち切り、送り直す
 */
@ConfigurationProperties("app.payment")
public record PaymentProperties(
    String baseUrl, String webhookSecret, Duration connectTimeout, Duration readTimeout) {

  public PaymentProperties {
    if (connectTimeout == null) {
      connectTimeout = Duration.ofSeconds(2);
    }
    if (readTimeout == null) {
      readTimeout = Duration.ofSeconds(5);
    }
  }
}
