package jp.kakuu.bulkywaste.config;

import jp.kakuu.bulkywaste.application.RefundService;
import jp.kakuu.bulkywaste.application.ReservationSweeper;
import jp.kakuu.bulkywaste.application.SettlementService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 定時の処理。起動のきっかけは本物の時計の間隔だが、何をするかは差し替えた {@code Clock} で決める （日時を指定して起動すれば、締め切り・30 分・夜の 1
 * 時の集計がその日時で動く。依頼書 8 章）。
 *
 * <p>試験では {@code app.scheduling.enabled=false} にして、各処理を直接呼ぶ。
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {

  private static final Logger log = LoggerFactory.getLogger(SchedulingConfig.class);

  private final ReservationSweeper sweeper;
  private final RefundService refunds;
  private final SettlementService settlements;

  public SchedulingConfig(
      ReservationSweeper sweeper, RefundService refunds, SettlementService settlements) {
    this.sweeper = sweeper;
    this.refunds = refunds;
    this.settlements = settlements;
  }

  @Scheduled(fixedDelayString = "${app.scheduling.sweep-interval:30s}", initialDelayString = "10s")
  public void sweep() {
    sweeper.sweep();
  }

  @Scheduled(fixedDelayString = "${app.scheduling.refund-interval:30s}", initialDelayString = "15s")
  public void retryRefunds() {
    refunds.retryPending();
  }

  /** 毎分見て、1 時を過ぎていれば前の日まで、まだ作っていない日を作る。起動したときにも作る。 */
  @Scheduled(
      fixedDelayString = "${app.scheduling.settlement-interval:60s}",
      initialDelayString = "20s")
  public void settle() {
    var made = settlements.catchUp();
    if (!made.isEmpty()) {
      log.info("夜の集計を作りました: {}", made);
    }
  }

  @EventListener(ApplicationReadyEvent.class)
  public void onReady() {
    settle();
  }
}
