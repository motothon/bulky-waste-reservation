package jp.kakuu.bulkywaste.web;

import jakarta.servlet.http.HttpServletResponse;
import java.security.Principal;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** ログインと、初回パスワードの変更。 */
@Controller
public class AccountController {

  static final int MIN_LENGTH = 12;

  /** bcrypt が扱える長さの上限（UTF-8 のバイト数）。超えるとハッシュにできない。 */
  static final int MAX_BYTES = 72;

  private final JdbcClient jdbc;
  private final PasswordEncoder encoder;
  private final CurrentUser currentUser;

  public AccountController(JdbcClient jdbc, PasswordEncoder encoder, CurrentUser currentUser) {
    this.jdbc = jdbc;
    this.encoder = encoder;
    this.currentUser = currentUser;
  }

  @GetMapping("/login")
  public String login() {
    return "login";
  }

  @GetMapping("/account/password")
  public String passwordForm(Principal principal, Model model) {
    model.addAttribute("user", currentUser.of(principal));
    return "password";
  }

  @PostMapping("/account/password")
  public String change(
      Principal principal,
      @RequestParam String current,
      @RequestParam String next,
      @RequestParam String confirm,
      Model model,
      HttpServletResponse response) {
    var user = currentUser.of(principal);
    String hash =
        jdbc.sql("SELECT password_hash FROM app_user WHERE id = :id")
            .param("id", user.id())
            .query(String.class)
            .single();
    String error = null;
    if (!encoder.matches(current, hash)) {
      error = "今のパスワードが違います";
    } else if (next.strip().length() < MIN_LENGTH) {
      error = "新しいパスワードは " + MIN_LENGTH + " 文字以上にしてください";
    } else if (next.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_BYTES) {
      error = "新しいパスワードが長すぎます（半角で " + MAX_BYTES + " 文字、全角で 24 文字まで）";
    } else if (!next.equals(confirm)) {
      error = "確認のパスワードが一致しません";
    } else if (encoder.matches(next, hash)) {
      error = "今と同じパスワードは使えません";
    }
    if (error != null) {
      response.setStatus(422);
      model.addAttribute("user", user);
      model.addAttribute("error", error);
      return "password";
    }
    jdbc.sql("UPDATE app_user SET password_hash = :h, must_change_password = false WHERE id = :id")
        .param("h", encoder.encode(next))
        .param("id", user.id())
        .update();
    return "redirect:"
        + ("VENDOR".equals(user.role()) ? "/vendor/collections" : "/staff/reservations");
  }
}
