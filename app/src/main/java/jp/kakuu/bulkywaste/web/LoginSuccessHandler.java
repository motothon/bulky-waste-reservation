package jp.kakuu.bulkywaste.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

/** ログインしたら、初回パスワードのままの人はパスワードの変更へ、それ以外は役割ごとの最初の画面へ。 */
@Component
public class LoginSuccessHandler implements AuthenticationSuccessHandler {

  private final CurrentUser currentUser;

  public LoginSuccessHandler(CurrentUser currentUser) {
    this.currentUser = currentUser;
  }

  @Override
  public void onAuthenticationSuccess(
      HttpServletRequest request, HttpServletResponse response, Authentication authentication)
      throws IOException {
    var user = currentUser.load(authentication.getName());
    String target;
    if (user.mustChangePassword()) {
      target = "/account/password";
    } else if ("VENDOR".equals(user.role())) {
      target = "/vendor/collections";
    } else {
      target = "/staff/reservations";
    }
    response.sendRedirect(request.getContextPath() + target);
  }
}
