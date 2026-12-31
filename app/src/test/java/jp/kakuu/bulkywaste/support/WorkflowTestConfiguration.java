package jp.kakuu.bulkywaste.support;

import java.time.LocalDateTime;
import jp.kakuu.bulkywaste.domain.time.JapanTime;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** 時計・決済会社・メールを、試験から動かせるものに差し替える。 */
@TestConfiguration(proxyBeanMethods = false)
public class WorkflowTestConfiguration {

  @Bean
  @Primary
  public MutableClock mutableClock() {
    return new MutableClock(
        LocalDateTime.parse("2027-04-20T10:00:00").atZone(JapanTime.ZONE).toInstant());
  }

  @Bean
  @Primary
  public FakePaymentGateway fakePaymentGateway() {
    return new FakePaymentGateway();
  }

  @Bean
  @Primary
  public FakeMailSender fakeMailSender() {
    return new FakeMailSender();
  }

  @Bean
  public World world(
      org.springframework.jdbc.core.simple.JdbcClient jdbc,
      MutableClock clock,
      FakePaymentGateway gateway,
      FakeMailSender mail,
      jp.kakuu.bulkywaste.infra.WebhookSignature signature) {
    return new World(jdbc, clock, gateway, mail, signature);
  }
}
