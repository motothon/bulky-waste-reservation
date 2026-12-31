package jp.kakuu.bulkywaste.account;

import java.util.Map;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/** Flyway で入れた初期アカウントのうち、パスワードがまだ無い人にだけ初回パスワードのハッシュを入れる。 一度入れた後は環境変数を変えても上書きしない（何回起動しても同じ結果になる）。 */
@Component
public class InitialAccountPasswordProvisioner implements InitializingBean {

  static final int MIN_LENGTH = 12;

  private final JdbcClient jdbc;
  private final PasswordEncoder encoder;
  private final InitialAccountProperties properties;

  public InitialAccountPasswordProvisioner(
      JdbcClient jdbc, PasswordEncoder encoder, InitialAccountProperties properties) {
    this.jdbc = jdbc;
    this.encoder = encoder;
    this.properties = properties;
  }

  @Override
  public void afterPropertiesSet() {
    provision();
  }

  public void provision() {
    Map<String, String> passwordByRole =
        Map.of(
            "STAFF",
            nullToEmpty(properties.staffPassword()),
            "VENDOR",
            nullToEmpty(properties.vendorPassword()));
    passwordByRole.forEach(this::provisionRole);
  }

  private void provisionRole(String role, String password) {
    long missing =
        jdbc.sql("SELECT count(*) FROM app_user WHERE role = :r AND password_hash IS NULL")
            .param("r", role)
            .query(Long.class)
            .single();
    if (missing == 0) {
      return;
    }
    // 空白は数えない（空白だけの値で通さない）
    if (password.codePoints().filter(c -> !Character.isWhitespace(c)).count() < MIN_LENGTH) {
      throw new IllegalStateException(
          "初期アカウント("
              + role
              + ")の初回パスワードが未設定か "
              + MIN_LENGTH
              + " 文字未満です。環境変数 INITIAL_"
              + role
              + "_PASSWORD を設定してください");
    }
    var users =
        jdbc.sql("SELECT id FROM app_user WHERE role = :r AND password_hash IS NULL")
            .param("r", role)
            .query(Long.class)
            .list();
    for (Long id : users) {
      jdbc.sql(
              "UPDATE app_user SET password_hash = :h, must_change_password = true"
                  + " WHERE id = :id AND password_hash IS NULL")
          .param("h", encoder.encode(password))
          .param("id", id)
          .update();
    }
  }

  private static String nullToEmpty(String s) {
    return s == null ? "" : s;
  }
}
