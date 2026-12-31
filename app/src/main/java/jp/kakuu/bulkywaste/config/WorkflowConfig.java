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
      // 別のスレッドで動かして終わるのを待つ（待つ間は呼び出し側が DB の接続を持ったままなので、試験の接続の数は
      // 同時に動かすトランザクションの数より多くしておく。application-test.yml）。同じスレッドで動かすと、コミット後の処理がコミット済みの
      // トランザクションに入ってしまい、書いた結果が残らない（本番の非同期と同じ形にする）
      return task -> {
        Thread t = Thread.ofVirtual().start(task);
        try {
          t.join();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      };
    }
    // 同時に走る数は絞らない。絞ると、コミットの直後（DB の接続をまだ返していない時点）で呼び出し側が待たされ、
    // 混んだときに接続を持ったまま全員が待ち合う。外へ出る数は DB の接続の数（送った結果を書くため）で自然に絞られる
    var executor = new SimpleAsyncTaskExecutor("side-effect-");
    executor.setVirtualThreads(true);
    return executor;
  }
}
