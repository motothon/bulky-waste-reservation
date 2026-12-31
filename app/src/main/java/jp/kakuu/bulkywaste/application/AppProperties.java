package jp.kakuu.bulkywaste.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param publicBaseUrl 住民がブラウザで開くアプリの URL（メールと決済からの戻り先に使う）
 * @param mailFrom 送るメールの差出人
 * @param holdDuration 支払いの途中の枠を取っておく時間（Q-1。30 分）
 */
@ConfigurationProperties("app")
public record AppProperties(String publicBaseUrl, String mailFrom, Duration holdDuration) {

  public AppProperties {
    if (publicBaseUrl == null || publicBaseUrl.isBlank()) {
      publicBaseUrl = "http://localhost:18080";
    }
    publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
    if (mailFrom == null || mailFrom.isBlank()) {
      mailFrom = "noreply@city.example.invalid";
    }
    if (holdDuration == null) {
      holdDuration = Duration.ofMinutes(30);
    }
  }

  public String confirmationUrl(String token) {
    return publicBaseUrl + "/r/" + token;
  }
}
