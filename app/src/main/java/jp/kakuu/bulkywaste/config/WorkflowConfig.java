package jp.kakuu.bulkywaste.config;

import jp.kakuu.bulkywaste.domain.calendar.BusinessCalendar;
import jp.kakuu.bulkywaste.domain.calendar.ReceptionPolicy;
import jp.kakuu.bulkywaste.domain.reservation.ChangeRules;
import jp.kakuu.bulkywaste.infra.PaymentProperties;
import jp.kakuu.bulkywaste.infra.WebhookSignature;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;

@Configuration(proxyBeanMethods = false)
public class WorkflowConfig {

  @Bean
  public ChangeRules changeRules(BusinessCalendar calendar, ReceptionPolicy receptionPolicy) {
    return new ChangeRules(calendar, receptionPolicy);
  }

  @Bean
  public WebhookSignature webhookSignature(PaymentProperties properties) {
    return new WebhookSignature(properties.webhookSecret());
  }

  /** コミット後の送信（返金・メール）。仮想スレッドで、画面の応答を待たせない。試験では同期にして結果を確かめる。 */
  @Bean
  public TaskExecutor sideEffectExecutor(@Value("${app.side-effects.async:true}") boolean async) {
    if (!async) {
      return new SyncTaskExecutor();
    }
    var executor = new SimpleAsyncTaskExecutor("side-effect-");
    executor.setVirtualThreads(true);
    executor.setConcurrencyLimit(16);
    return executor;
  }
}
