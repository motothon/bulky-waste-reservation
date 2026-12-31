package jp.kakuu.bulkywaste.account;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

/** 職員と業者のログイン情報を app_user 表から読む。初期パスワードが未設定の人はログインできない。 */
@Service
public class AccountUserDetailsService implements UserDetailsService {

  private final JdbcClient jdbc;

  public AccountUserDetailsService(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public UserDetails loadUserByUsername(String username) {
    return jdbc.sql(
            "SELECT username, password_hash, role, enabled FROM app_user"
                + " WHERE username = :u AND password_hash IS NOT NULL")
        .param("u", username)
        .query((rs, n) ->
            User.withUsername(rs.getString("username"))
                .password(rs.getString("password_hash"))
                .roles(rs.getString("role"))
                .disabled(!rs.getBoolean("enabled"))
                .build())
        .optional()
        .orElseThrow(() -> new UsernameNotFoundException(username));
  }
}
