package jp.kakuu.bulkywaste.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * コミットした後に、外への送信（返金の依頼・メール）を走らせる。送れなかった分は DB に残り、見回りが送り直す。
 *
 * <p>ロールバックしたときは走らない（取り消していない業務の結果を外へ出さない）。
 */
@Component
public class AfterCommit {

  private static final Logger log = LoggerFactory.getLogger(AfterCommit.class);

  private final TaskExecutor executor;

  public AfterCommit(TaskExecutor sideEffectExecutor) {
    this.executor = sideEffectExecutor;
  }

  public void run(Runnable task) {
    Runnable safe =
        () -> {
          try {
            task.run();
          } catch (RuntimeException e) {
            log.warn("コミット後の処理に失敗しました（見回りで送り直します）", e);
          }
        };
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      executor.execute(safe);
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            executor.execute(safe);
          }
        });
  }
}
