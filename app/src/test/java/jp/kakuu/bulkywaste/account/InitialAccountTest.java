package jp.kakuu.bulkywaste.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jp.kakuu.bulkywaste.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;

@IntegrationTest
class InitialAccountTest {

  @Autowired UserDetailsService users;
  @Autowired PasswordEncoder encoder;
  @Autowired JdbcClient jdbc;

  @Test
  void 職員3人は環境から渡した初回パスワードでログインでき_平文は残らない() {
    for (String name : new String[] {"staff01", "staff02", "staff03"}) {
      var user = users.loadUserByUsername(name);
      assertThat(encoder.matches("test-only-staff-pass", user.getPassword())).isTrue();
      assertThat(user.getPassword()).doesNotContain("test-only-staff-pass");
      assertThat(user.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_STAFF");
    }
    assertThat(
            jdbc.sql("SELECT bool_and(must_change_password) FROM app_user")
                .query(Boolean.class)
                .single())
        .isTrue();
  }

  @Test
  void 業者は業者の初回パスワードを使い_職員のパスワードでは入れない() {
    var vendor = users.loadUserByUsername("vendor-east");

    assertThat(encoder.matches("test-only-vendor-pass", vendor.getPassword())).isTrue();
    assertThat(encoder.matches("test-only-staff-pass", vendor.getPassword())).isFalse();
  }

  @Test
  void 二回目以降の起動で環境の値が変わっても上書きしない() {
    var again =
        new InitialAccountPasswordProvisioner(
            jdbc,
            encoder,
            new InitialAccountProperties("another-password-123", "another-password-456"));
    again.provision();

    assertThat(
            encoder.matches(
                "test-only-staff-pass", users.loadUserByUsername("staff01").getPassword()))
        .isTrue();
  }

  @org.junit.jupiter.params.ParameterizedTest(name = "[{0}]")
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"", "short", "            ", "  abc  def   "})
  void 初回パスワードが短いか空白だけか未設定なら起動を止める(String weak) {
    jdbc.sql(
            "INSERT INTO app_user (username, display_name, role) VALUES ('staff-new', '新人', 'STAFF')")
        .update();
    try {
      var provisioner =
          new InitialAccountPasswordProvisioner(
              jdbc, encoder, new InitialAccountProperties(weak, "test-only-vendor-pass"));

      assertThatThrownBy(provisioner::provision)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("INITIAL_STAFF_PASSWORD");
    } finally {
      jdbc.sql("DELETE FROM app_user WHERE username = 'staff-new'").update();
    }
  }
}
