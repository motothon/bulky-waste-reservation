package jp.kakuu.bulkywaste.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 初回パスワードのままの職員・業者は、パスワードを変えるまで職員・業者の画面を使えない（PR #1 の【要判断】1）。 */
@Configuration(proxyBeanMethods = false)
public class PasswordChangeGate implements WebMvcConfigurer {

  private final CurrentUser currentUser;

  public PasswordChangeGate(CurrentUser currentUser) {
    this.currentUser = currentUser;
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry
        .addInterceptor(
            new HandlerInterceptor() {
              @Override
              public boolean preHandle(
                  HttpServletRequest request, HttpServletResponse response, Object handler)
                  throws Exception {
                var principal = request.getUserPrincipal();
                if (principal != null && currentUser.of(principal).mustChangePassword()) {
                  response.sendRedirect(request.getContextPath() + "/account/password");
                  return false;
                }
                return true;
              }
            })
        // /apply もログインした職員が通ると電話の申し込みになるので含める（ログインしていない住民は素通り）
        .addPathPatterns("/staff/**", "/vendor/**", "/apply", "/apply/**");
  }
}
