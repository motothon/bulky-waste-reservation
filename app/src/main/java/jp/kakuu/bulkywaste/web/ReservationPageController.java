package jp.kakuu.bulkywaste.web;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import jp.kakuu.bulkywaste.application.Actor;
import jp.kakuu.bulkywaste.application.Catalog;
import jp.kakuu.bulkywaste.application.PaymentService;
import jp.kakuu.bulkywaste.application.ReservationCommands;
import jp.kakuu.bulkywaste.application.ReservationStore;
import jp.kakuu.bulkywaste.domain.calendar.BusinessCalendar;
import jp.kakuu.bulkywaste.domain.reservation.ItemLine;
import jp.kakuu.bulkywaste.domain.reservation.ReservationStatus;
import jp.kakuu.bulkywaste.domain.reservation.RuleViolation;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * 申し込みの確認（住民。依頼書 3.2）。申し込んだ人だけに届く URL（/r/{推測できない値}）で開く。
 * 受付番号・内容・支払いの状況・収集の結果を見せ、支払い・品目を減らす・収集日を変える・取り消すができる。
 */
@Controller
public class ReservationPageController {

  static final String SESSION_TOKENS = "reservationTokens";

  private final ReservationStore store;
  private final ReservationCommands commands;
  private final PaymentService payments;
  private final Catalog catalog;
  private final BusinessCalendar calendar;
  private final Clock clock;

  public ReservationPageController(
      ReservationStore store,
      ReservationCommands commands,
      PaymentService payments,
      Catalog catalog,
      BusinessCalendar calendar,
      Clock clock) {
    this.store = store;
    this.commands = commands;
    this.payments = payments;
    this.catalog = catalog;
    this.calendar = calendar;
    this.clock = clock;
  }

  /** 決済の画面から戻ってきたときに確認画面へ戻すため、このブラウザで開いた URL だけをセッションに覚える。 */
  @SuppressWarnings("unchecked")
  static void remember(HttpSession session, long reservationId, String token) {
    var tokens = (Map<Long, String>) session.getAttribute(SESSION_TOKENS);
    if (tokens == null) {
      tokens = new HashMap<>();
    }
    tokens.put(reservationId, token);
    session.setAttribute(SESSION_TOKENS, tokens);
  }

  @SuppressWarnings("unchecked")
  static String remembered(HttpSession session, long reservationId) {
    var tokens = (Map<Long, String>) session.getAttribute(SESSION_TOKENS);
    return tokens == null ? null : tokens.get(reservationId);
  }

  @GetMapping("/r/{token}")
  public String show(@PathVariable String token, Model model, HttpSession session) {
    var r = store.findByToken(token).orElseThrow();
    // 支払いの途中なら、まず決済会社に照会する（画面を閉じても払われていることがある）
    if (r.status() == ReservationStatus.AWAITING_PAYMENT) {
      store
          .currentPayment(r.id())
          .filter(p -> p.status() == ReservationStore.PaymentStatus.PENDING)
          .ifPresent(p -> payments.reconcile(p.providerPaymentId()));
      r = store.find(r.id()).orElseThrow();
    }
    remember(session, r.id(), token);
    fill(model, r, token);
    return "reservation";
  }

  @PostMapping("/r/{token}/pay")
  public String pay(@PathVariable String token, Model model, HttpServletResponse response) {
    var r = store.findByToken(token).orElseThrow();
    try {
      return "redirect:" + payments.startPayment(r.id());
    } catch (RuleViolation e) {
      return error(model, response, r, token, e);
    }
  }

  @PostMapping("/r/{token}/reduce")
  public String reduce(
      @PathVariable String token,
      @RequestParam Map<String, String> params,
      Model model,
      HttpServletResponse response,
      RedirectAttributes flash) {
    var r = store.findByToken(token).orElseThrow();
    try {
      int refund = commands.reduceItems(r.id(), quantities(params), Actor.RESIDENT);
      flash.addFlashAttribute(
          "notice",
          "品目を減らしました。" + (refund > 0 ? "返す金額は " + String.format("%,d", refund) + " 円です。" : ""));
      return "redirect:/r/" + token;
    } catch (RuleViolation e) {
      return error(model, response, r, token, e);
    }
  }

  @PostMapping("/r/{token}/change-date")
  public String changeDate(
      @PathVariable String token,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate collectionDate,
      Model model,
      HttpServletResponse response,
      RedirectAttributes flash) {
    var r = store.findByToken(token).orElseThrow();
    try {
      commands.changeDate(r.id(), collectionDate, Actor.RESIDENT);
      flash.addFlashAttribute("notice", "収集日を変えました。");
      return "redirect:/r/" + token;
    } catch (RuleViolation e) {
      return error(model, response, r, token, e);
    }
  }

  @PostMapping("/r/{token}/cancel")
  public String cancel(
      @PathVariable String token,
      Model model,
      HttpServletResponse response,
      RedirectAttributes flash) {
    var r = store.findByToken(token).orElseThrow();
    try {
      int refund = commands.cancel(r.id(), Actor.RESIDENT);
      flash.addFlashAttribute(
          "notice",
          "申し込みを取り消しました。" + (refund > 0 ? "返す金額は " + String.format("%,d", refund) + " 円です。" : ""));
      return "redirect:/r/" + token;
    } catch (RuleViolation e) {
      return error(model, response, r, token, e);
    }
  }

  /** フォームの quantities[品目ID]=個数 を読む。形が違う値は 400。 */
  static Map<Integer, Integer> quantities(Map<String, String> params) {
    var result = new LinkedHashMap<Integer, Integer>();
    var pattern = java.util.regex.Pattern.compile("quantities\\[(\\d{1,4})]");
    for (var e : params.entrySet()) {
      var m = pattern.matcher(e.getKey());
      if (!m.matches()) {
        continue;
      }
      String v = e.getValue() == null ? "" : e.getValue().strip();
      if (!v.matches("\\d{1,2}")) {
        throw new BadRequest("個数は 0〜10 の数字です");
      }
      result.put(Integer.parseInt(m.group(1)), Integer.parseInt(v));
    }
    return result;
  }

  private String error(
      Model model,
      HttpServletResponse response,
      ReservationStore.Reservation r,
      String token,
      RuleViolation e) {
    response.setStatus(
        e.kind().conflict()
            ? HttpStatus.CONFLICT.value()
            : HttpStatus.UNPROCESSABLE_CONTENT.value());
    model.addAttribute("ruleError", e.getMessage());
    fill(model, store.find(r.id()).orElseThrow(), token);
    return "reservation";
  }

  private void fill(Model model, ReservationStore.Reservation r, String token) {
    var items = store.items(r.id());
    var now = clock.instant();
    boolean changeOpen =
        r.status().isChangeable() && calendar.changeDeadline(r.collectionDate()).isOpenAt(now);
    var current = store.currentPayment(r.id()).orElse(null);
    boolean payable =
        r.status() == ReservationStatus.AWAITING_PAYMENT
            && r.holdExpiresAt() != null
            && now.isBefore(r.holdExpiresAt())
            && calendar.applicationDeadline(r.collectionDate()).isOpenAt(now);
    model.addAttribute("r", r);
    model.addAttribute("token", token);
    model.addAttribute("items", items);
    model.addAttribute("totalYen", ItemLine.totalYen(items));
    model.addAttribute("payments", store.payments(r.id()));
    model.addAttribute("refunds", store.refunds(r.id()));
    model.addAttribute("currentPayment", current);
    model.addAttribute("payable", payable);
    model.addAttribute("changeOpen", changeOpen);
    model.addAttribute("changeDeadline", calendar.changeDeadline(r.collectionDate()).at());
    model.addAttribute(
        "dateOptions",
        changeOpen
            ? catalog.selectableDates(r.districtId()).stream()
                .filter(o -> !o.date().equals(r.collectionDate()))
                .toList()
            : java.util.List.of());
  }
}
