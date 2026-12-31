package jp.kakuu.bulkywaste.db;

import static org.assertj.core.api.Assertions.assertThat;

import jp.kakuu.bulkywaste.support.IntegrationTest;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@IntegrationTest
class MigrationTest {

  @Autowired Flyway flyway;

  @Test
  void 空のDBに最初から最後まで適用され_二回目は何も適用しない() {
    // 起動時に空の DB へ一度流れている。全部が成功しているか
    var applied = flyway.info().applied();
    assertThat(applied).isNotEmpty();
    assertThat(applied).allMatch(m -> m.getState() == MigrationState.SUCCESS);
    assertThat(flyway.info().pending()).isEmpty();

    var second = flyway.migrate();

    assertThat(second.migrationsExecuted).isZero();
    assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
  }
}
