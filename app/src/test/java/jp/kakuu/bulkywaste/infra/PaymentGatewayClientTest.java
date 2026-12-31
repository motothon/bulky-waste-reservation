package jp.kakuu.bulkywaste.infra;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import jp.kakuu.bulkywaste.application.PaymentGateway.RefundOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;

/** 決済会社の返金の返事の読み方。断られたと言い切れるとき以外は「分からない」にして、同じ request_id で送り直す。 */
class PaymentGatewayClientTest {

  HttpServer server;

  private PaymentGatewayClient clientAnswering(int status) throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/refunds",
        ex -> {
          byte[] body = "{\"error\":\"x\"}".getBytes(StandardCharsets.UTF_8);
          ex.getResponseHeaders().add("Content-Type", "application/json");
          ex.sendResponseHeaders(status, body.length);
          ex.getResponseBody().write(body);
          ex.close();
        });
    server.start();
    var props =
        new PaymentProperties(
            "http://127.0.0.1:" + server.getAddress().getPort(),
            "secret",
            Duration.ofSeconds(1),
            Duration.ofSeconds(2));
    return new PaymentGatewayClient(RestClient.builder(), props);
  }

  @AfterEach
  void stop() {
    if (server != null) {
      server.stop(0);
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {408, 409, 425, 429})
  void 混んでいる_待ちきれない_処理中の返事は断りではなく分からないにする(int status) throws Exception {
    assertThat(clientAnswering(status).refund("p1", 100, "rid"))
        .isInstanceOf(RefundOutcome.Unknown.class);
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 404, 422})
  void 返金できないと言い切る返事は断りにする(int status) throws Exception {
    assertThat(clientAnswering(status).refund("p1", 100, "rid"))
        .isInstanceOfSatisfying(
            RefundOutcome.Rejected.class, r -> assertThat(r.httpStatus()).isEqualTo(status));
  }
}
