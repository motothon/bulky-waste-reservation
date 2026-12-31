package jp.kakuu.bulkywaste.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

/** コミット後の送信は、混んでいても呼び出し側（DB の接続を持ったままのコミット直後）を待たせない。 */
class SideEffectExecutorTest {

  @Test
  void 送信が50本たまっていても_次の送信を頼む側はすぐ戻る() throws Exception {
    var executor = new WorkflowConfig().sideEffectExecutor(true);
    var release = new CountDownLatch(1);
    var done = new CountDownLatch(51);
    // 絞りがあると、絞りを超えた分で execute が戻らなくなる（ここで 2 秒を超えて失敗する）
    org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
        Duration.ofSeconds(2), () -> submitAll(executor, release, done));
    release.countDown();
    assertThat(done.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
  }

  private static void submitAll(
      org.springframework.core.task.TaskExecutor executor,
      CountDownLatch release,
      CountDownLatch done) {
    for (int i = 0; i < 51; i++) {
      executor.execute(() -> {
        try {
          release.await();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        done.countDown();
      });
    }
  }
}
