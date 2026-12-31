package jp.kakuu.bulkywaste.config;

import jp.kakuu.bulkywaste.web.LoginSuccessHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;

/**
 * 住民の画面はログインなし（確認画面は推測できない URL で開く）。職員と業者はログインし、役割で画面を分ける。
 *
 * <p>決済会社の通知だけは CSRF の検査を外し、署名（X-Signature）で確かめる。
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

  @Bean
  public SecurityFilterChain securityFilterChain(HttpSecurity http, LoginSuccessHandler success)
      throws Exception {
    http.authorizeHttpRequests(auth ->
            auth.requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info")
                .permitAll()
                .requestMatchers("/webjars/**", "/css/**", "/js/**", "/favicon.ico", "/error")
                .permitAll()
                .requestMatchers("/", "/apply", "/apply/**", "/r/**", "/payment-return")
                .permitAll()
                .requestMatchers("/api/payments/webhook")
                .permitAll()
                .requestMatchers("/login")
                .permitAll()
                .requestMatchers("/staff/**")
                .hasRole("STAFF")
                .requestMatchers("/vendor/**")
                .hasRole("VENDOR")
                .anyRequest()
                .authenticated())
        .formLogin(form -> form.loginPage("/login").successHandler(success).permitAll())
        .logout(logout -> logout.logoutUrl("/logout").logoutSuccessUrl("/login?logout"))
        .csrf(csrf -> csrf.ignoringRequestMatchers("/api/payments/webhook"))
        .headers(headers ->
            headers
                // 確認画面の URL が、決済の画面などへ Referer で漏れないようにする
                .referrerPolicy(r -> r.policy(ReferrerPolicy.NO_REFERRER))
                .contentSecurityPolicy(csp ->
                    csp.policyDirectives(
                        "default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self';"
                            + " form-action 'self' http: https:; frame-ancestors 'none'")));
    return http.build();
  }

  @Bean
  public PasswordEncoder passwordEncoder() {
    return PasswordEncoderFactories.createDelegatingPasswordEncoder();
  }
}
