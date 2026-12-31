package jp.kakuu.bulkywaste.web;

import java.security.Principal;
import jp.kakuu.bulkywaste.application.Actor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** ログインしている職員・業者を、監査ログに書く利用者 ID に直す。 */
@Component
public class CurrentUser {

  public record User(
      long id, String username, String displayName, String role, boolean mustChangePassword) {
    public Actor actor() {
      return "VENDOR".equals(role) ? Actor.vendor(id) : Actor.staff(id);
    }
  }

  private final JdbcClient jdbc;

  public CurrentUser(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public User load(String username) {
    return jdbc.sql(
            "SELECT id, username, display_name, role, must_change_password FROM app_user WHERE username = :u")
        .param("u", username)
        .query((rs, n) ->
            new User(
                rs.getLong("id"),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("role"),
                rs.getBoolean("must_change_password")))
        .single();
  }

  public User of(Principal principal) {
    return load(principal.getName());
  }
}
