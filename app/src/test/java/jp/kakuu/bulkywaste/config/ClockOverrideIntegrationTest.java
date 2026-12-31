package jp.kakuu.bulkywaste.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import jp.kakuu.bulkywaste.support.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/** 起動の設定で日時を指定すると、アプリの「今」がその日時になり、外から確かめられる。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"app.clock.start=2027-04-28T16:59:00+09:00", "app.clock.mode=FIXED"})
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ClockOverrideIntegrationTest {

  @LocalServerPort int port;

  private HttpResponse<String> get(String path) throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      return client.send(
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
          HttpResponse.BodyHandlers.ofString());
    }
  }

  @Test
  void actuator_infoに指定した日時が出る_ヘルスチェックは認証なしでUP() throws Exception {
    var info = get("/actuator/info");
    var health = get("/actuator/health");

    assertThat(info.statusCode()).isEqualTo(200);
    assertThat(info.body()).contains("\"now\":\"2027-04-28T16:59+09:00[Asia/Tokyo]\"");
    assertThat(info.body()).contains("\"overridden\":true");
    assertThat(health.statusCode()).isEqualTo(200);
    assertThat(health.body()).contains("\"status\":\"UP\"");
  }

  @Test
  void ほかの画面はログインが要る() throws Exception {
    assertThat(get("/anything").statusCode()).isIn(302, 401, 403);
  }
}
