package jp.kakuu.bulkywaste.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** メールの代役（Mailpit）の契約: 送ったメールを取り出せること、送信失敗を選んで起こせること。 */
@Testcontainers
class MailpitContractTest {

  /** compose と同じ版。 */
  static final String MAILPIT_IMAGE = "axllent/mailpit:v1.35.1";

  @Container
  static final GenericContainer<?> MAILPIT =
      new GenericContainer<>(DockerImageName.parse(MAILPIT_IMAGE))
          .withCommand("--enable-chaos")
          .withExposedPorts(1025, 8025);

  private final HttpClient http = HttpClient.newHttpClient();
  private final JsonMapper json = JsonMapper.builder().build();
  private JavaMailSenderImpl sender;

  @BeforeEach
  void setUp() throws Exception {
    sender = new JavaMailSenderImpl();
    sender.setHost(MAILPIT.getHost());
    sender.setPort(MAILPIT.getMappedPort(1025));
    sender.setDefaultEncoding("UTF-8");
    api("DELETE", "/api/v1/messages", null);
    setChaos("{}");
  }

  @AfterEach
  void tearDown() throws Exception {
    setChaos("{}");
  }

  private HttpResponse<String> api(String method, String path, String body) throws Exception {
    var builder =
        HttpRequest.newBuilder(
                URI.create(
                    "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + path))
            .header("Content-Type", "application/json")
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body));
    return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  private void setChaos(String triggers) throws Exception {
    var res = api("PUT", "/api/v1/chaos", triggers);
    assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
  }

  private SimpleMailMessage message() {
    var m = new SimpleMailMessage();
    m.setFrom("noreply@city.example.invalid");
    m.setTo("taro@example.invalid");
    m.setSubject("【架空市】粗大ごみの申し込みを受け付けました");
    m.setText("受付番号: R-0001\n支払いの案内: https://example.invalid/pay");
    return m;
  }

  @Test
  void 送ったメールの宛先_件名_本文を試験から取り出せる() throws Exception {
    sender.send(message());

    JsonNode list = json.readTree(api("GET", "/api/v1/messages", null).body());
    assertThat(list.get("total").asInt()).isEqualTo(1);
    String id = list.get("messages").get(0).get("ID").asString();
    JsonNode detail = json.readTree(api("GET", "/api/v1/message/" + id, null).body());

    assertThat(detail.get("To").get(0).get("Address").asString()).isEqualTo("taro@example.invalid");
    assertThat(detail.get("Subject").asString()).isEqualTo("【架空市】粗大ごみの申し込みを受け付けました");
    assertThat(detail.get("Text").asString()).contains("受付番号: R-0001");
  }

  @Test
  void 送信失敗を選ぶと送信が失敗として観測でき_メールは届かない() throws Exception {
    setChaos("{\"Recipient\":{\"ErrorCode\":451,\"Probability\":100}}");

    assertThatThrownBy(() -> sender.send(message())).isInstanceOf(MailSendException.class);

    JsonNode list = json.readTree(api("GET", "/api/v1/messages", null).body());
    assertThat(list.get("total").asInt()).isZero();
  }
}
