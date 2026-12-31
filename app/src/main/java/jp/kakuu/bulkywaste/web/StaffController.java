package jp.kakuu.bulkywaste.web;

import jakarta.servlet.http.HttpServletResponse;
import java.security.Principal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import jp.kakuu.bulkywaste.application.Catalog;
import jp.kakuu.bulkywaste.application.ReservationCommands;
import jp.kakuu.bulkywaste.application.ReservationStore;
import jp.kakuu.bulkywaste.application.ScreenQueries;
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

/** 申し込みの一覧と詳細（職員。依頼書 3.3・3.4）。変更と取り消しは住民と同じ締め切りで、返金は締め切りの後でもできる。 */
@Controller
public class StaffController {

  private final ScreenQueries queries;
  private final ReservationStore store;
  private final ReservationCommands commands;
  private final Catalog catalog;
  private final BusinessCalendar calendar;
  private final CurrentUser currentUser;
  private final Clock clock;

  public StaffController(
      ScreenQueries queries,
      ReservationStore store,
      ReservationCommands commands,
      Catalog catalog,
      BusinessCalendar calendar,
      CurrentUser currentUser,
      Clock clock) {
    this.queries = queries;
    this.store = store;
    this.commands = commands;
    this.catalog = catalog;
    this.calendar = calendar;
    this.currentUser = currentUser;
    this.clock = clock;
  }

  @GetMapping("/staff/reservations")
  public String list(
      @RequestParam(required = false) String receptionNumber,
      @RequestParam(required = false) String name,
      @RequestParam(required = false) String phone,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate collectionDate,
      @RequestParam(required = false) ReservationStatus status,
      Model model) {
    var search = new ScreenQueries.Search(receptionNumber, name, phone, collectionDate, status);
    model.addAttribute("search", search);
    model.addAttribute("rows", queries.search(search));
    model.addAttribute("slots", queries.slotUsage(collectionDate));
    model.addAttribute("statuses", ReservationStatus.values());
    return "staff/reservations";
  }

  @GetMapping("/staff/reservations/{id}")
  public String detail(@PathVariable long id, Model model) {
    fill(model, store.find(id).orElseThrow());
    return "staff/reservation";
  }

  @PostMapping("/staff/reservations/{id}/reduce")
  public String reduce(
      @PathVariable long id,
      @RequestParam Map<String, String> params,
      Principal principal,
      Model model,
      HttpServletResponse response,
      RedirectAttributes flash) {
    return act(
        id,
        model,
        response,
        flash,
        "品目を減らしました",
        () ->
            commands.reduceItems(
                id,
                ReservationPageController.quantities(params),
                currentUser.of(principal).actor()));
  }

  @PostMapping("/staff/reservations/{id}/change-date")
  public String changeDate(
      @PathVariable long id,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate collectionDate,
      Principal principal,
      Model model,
      HttpServletResponse response,
      RedirectAttributes flash) {
    return act(
        id,
        model,
        response,
        flash,
        "収集日を変えました",
        () -> commands.changeDate(id, collectionDate, currentUser.of(principal).actor()));
  }

  @PostMapping("/staff/reservations/{id}/cancel")
  public String cancel(
      @PathVariable long id,
      Principal principal,
      Model model,
      HttpServletResponse response,
      RedirectAttributes flash) {
    return act(
        id,
        model,
        response,
        flash,
        "取り消しました",
        () -> commands.cancel(id, currentUser.of(principal).actor()));
  }

  @PostMapping("/staff/reservations/{id}/refund")
  public String refund(
      @PathVariable long id,
      @RequestParam String amountYen,
      @RequestParam String reason,
      Principal principal,
      Model model,
      HttpServletResponse response,
      RedirectAttributes flash) {
    String amountText = amountYen.strip().replace(",", "");
    if (!amountText.matches("\\d{1,7}") || reason.isBlank() || reason.length() > 500) {
      response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
      model.addAttribute("ruleError", "返金の金額（円の整数）と理由を入れてください");
      fill(model, store.find(id).orElseThrow());
      return "staff/reservation";
    }
    int amount = Integer.parseInt(amountText);
    return act(
        id,
        model,
        response,
        flash,
        "返金を依頼しました",
        () -> commands.staffRefund(id, amount, reason.strip(), currentUser.of(principal).actor()));
  }

  @PostMapping("/staff/reservations/{id}/attention/clear")
  public String clearAttention(
      @PathVariable long id,
      Principal principal,
      Model model,
      HttpServletResponse response,
      RedirectAttributes flash) {
    return act(
        id,
        model,
        response,
        flash,
        "確認済みにしました",
        () -> commands.clearAttention(id, currentUser.of(principal).actor()));
  }

  @PostMapping("/staff/reservations/{id}/mails/{mailId}/resend")
  public String resend(
      @PathVariable long id,
      @PathVariable long mailId,
      Principal principal,
      Model model,
      HttpServletResponse response,
      RedirectAttributes flash) {
    return act(
        id,
        model,
        response,
        flash,
        "メールを送り直しました",
        () -> commands.resendMail(id, mailId, currentUser.of(principal).actor()));
  }

  private String act(
      long id,
      Model model,
      HttpServletResponse response,
      RedirectAttributes flash,
      String done,
      Runnable action) {
    var r = store.find(id).orElseThrow();
    try {
      action.run();
      flash.addFlashAttribute("notice", done);
      return "redirect:/staff/reservations/" + id;
    } catch (RuleViolation e) {
      response.setStatus(
          e.kind().conflict()
              ? HttpStatus.CONFLICT.value()
              : HttpStatus.UNPROCESSABLE_CONTENT.value());
      model.addAttribute("ruleError", e.getMessage());
      fill(model, store.find(r.id()).orElseThrow());
      return "staff/reservation";
    }
  }

  private void fill(Model model, ReservationStore.Reservation r) {
    var items = store.items(r.id());
    var now = clock.instant();
    boolean changeOpen =
        r.status().isChangeable() && calendar.changeDeadline(r.collectionDate()).isOpenAt(now);
    var payments = store.payments(r.id());
    int refundable =
        payments.stream()
            .filter(ReservationStore.Payment::current)
            .mapToInt(ReservationStore.Payment::refundableYen)
            .sum();
    model.addAttribute("r", r);
    model.addAttribute("items", items);
    model.addAttribute("totalYen", ItemLine.totalYen(items));
    model.addAttribute("payments", payments);
    model.addAttribute("refunds", store.refunds(r.id()));
    model.addAttribute("mails", queries.mails(r.id()));
    model.addAttribute("mailUnsent", queries.mailUnsent(r.id()));
    model.addAttribute("audit", queries.audit(r.id()));
    model.addAttribute("changeOpen", changeOpen);
    model.addAttribute("changeDeadline", calendar.changeDeadline(r.collectionDate()).at());
    model.addAttribute("refundableYen", refundable);
    model.addAttribute(
        "dateOptions",
        changeOpen
            ? catalog.selectableDates(r.districtId()).stream()
                .filter(o -> !o.date().equals(r.collectionDate()))
                .toList()
            : java.util.List.of());
  }
}
