package jp.kakuu.bulkywaste.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 文字コード 0（NUL）を含む入力（クエリ・フォーム）は 400 で断る。PostgreSQL の text は NUL を入れられず、通すと DB
 * の失敗（500）になるため、画面ごとに確かめず入口の 1 か所で止める。JSON の通知は {@link WebhookController} で確かめる。
 */
@Component
// 文字コードを UTF-8 に決めるフィルター（最優先）より後に置く。先に読むと、フォームの日本語が ISO-8859-1 で
// 読まれて化ける（LoadTest で本物の HTTP の申し込みの氏名を確かめる）。ログインの確認（-100）より前
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
public class RejectNulCharacters extends OncePerRequestFilter {

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    for (var e : request.getParameterMap().entrySet()) {
      if (hasNul(e.getKey())
          || java.util.Arrays.stream(e.getValue()).anyMatch(RejectNulCharacters::hasNul)) {
        response.sendError(HttpServletResponse.SC_BAD_REQUEST, "入力に使えない文字が含まれています");
        return;
      }
    }
    chain.doFilter(request, response);
  }

  static boolean hasNul(String s) {
    return s != null && s.indexOf('\u0000') >= 0;
  }
}
