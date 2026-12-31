package jp.kakuu.bulkywaste.web;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.Map;
import jp.kakuu.bulkywaste.application.Actor;
import jp.kakuu.bulkywaste.application.Catalog;
import jp.kakuu.bulkywaste.application.ReservationCommands;
import jp.kakuu.bulkywaste.domain.reservation.RuleViolation;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** 申し込みの画面（依頼書 3.1）。住民は /apply、電話を受けた職員は /staff/apply で同じ画面を使う。 */
@Controller
public class ApplyController {

  private final Catalog catalog;
  private final ReservationCommands commands;
  private final CurrentUser currentUser;

  public ApplyController(Catalog catalog, ReservationCommands commands, CurrentUser currentUser) {
    this.catalog = catalog;
    this.commands = commands;
    this.currentUser = currentUser;
  }

  @GetMapping("/")
  public String root() {
    return "redirect:/apply";
  }

  @GetMapping({"/apply", "/staff/apply"})
  public String form(
      @ModelAttribute("form") ApplicationForm form, Model model, Principal principal) {
    fill(model, form, principal);
    return "apply";
  }

  /** 町名を選んだときに、担当の地区と申し込める収集日を出し直す（htmx）。 */
  @GetMapping({"/apply/dates", "/staff/apply/dates"})
  public String dates(@RequestParam(required = false) Integer townId, Model model) {
    model.addAttribute("town", townId == null ? null : catalog.town(townId).orElse(null));
    model.addAttribute(
        "dates",
        townId == null
            ? java.util.List.of()
            : catalog
                .town(townId)
                .map(t -> catalog.selectableDates(t.districtId()))
                .orElse(java.util.List.of()));
    model.addAttribute("selected", null);
    return "apply :: dates";
  }

  /** 品目と個数を選ぶと、手数料の合計を出し直す（htmx）。 */
  @GetMapping({"/apply/total", "/staff/apply/total"})
  public String total(@RequestParam Map<String, String> params, Model model) {
    var fees = new java.util.HashMap<Integer, Integer>();
    catalog.items().stream()
        .filter(Catalog.Item::accepted)
        .forEach(i -> fees.put(i.id(), i.feeYen()));
    int total = 0;
    int count = 0;
    for (var e : params.entrySet()) {
      var m = java.util.regex.Pattern.compile("quantities\\[(\\d{1,4})]").matcher(e.getKey());
      if (!m.matches() || e.getValue() == null || !e.getValue().matches("\\d{1,2}")) {
        continue;
      }
      Integer fee = fees.get(Integer.parseInt(m.group(1)));
      if (fee != null) {
        int q = Integer.parseInt(e.getValue());
        total += fee * q;
        count += q;
      }
    }
    model.addAttribute("totalYen", total);
    model.addAttribute("totalCount", count);
    return "apply :: total";
  }

  @PostMapping({"/apply", "/staff/apply"})
  public String submit(
      @Valid @ModelAttribute("form") ApplicationForm form,
      BindingResult binding,
      Model model,
      Principal principal,
      HttpSession session,
      HttpServletResponse response) {
    if (binding.hasErrors()) {
      response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
      fill(model, form, principal);
      return "apply";
    }
    Actor actor = actorOf(principal);
    try {
      var created = commands.apply(form.toApplication(), actor);
      if (actor.isStaff()) {
        return "redirect:/staff/reservations/" + created.reservationId() + "?created";
      }
      ReservationPageController.remember(session, created.reservationId(), created.token());
      return "redirect:/r/" + created.token();
    } catch (RuleViolation e) {
      response.setStatus(
          e.kind().conflict()
              ? HttpStatus.CONFLICT.value()
              : HttpStatus.UNPROCESSABLE_CONTENT.value());
      model.addAttribute("ruleError", e.getMessage());
      fill(model, form, principal);
      return "apply";
    }
  }

  /** 職員がログインしていれば代理入力（電話）。それ以外（業者を含む）は住民の申し込みとして扱う。 */
  private Actor actorOf(Principal principal) {
    if (principal == null) {
      return Actor.RESIDENT;
    }
    var user = currentUser.of(principal);
    return "STAFF".equals(user.role()) ? user.actor() : Actor.RESIDENT;
  }

  private void fill(Model model, ApplicationForm form, Principal principal) {
    model.addAttribute("towns", catalog.towns());
    model.addAttribute("items", catalog.items());
    boolean staff = actorOf(principal).isStaff();
    model.addAttribute("staffMode", staff);
    model.addAttribute("formAction", staff ? "/staff/apply" : "/apply");
    var town = form.getTownId() == null ? null : catalog.town(form.getTownId()).orElse(null);
    model.addAttribute("town", town);
    model.addAttribute(
        "dates", town == null ? java.util.List.of() : catalog.selectableDates(town.districtId()));
    model.addAttribute("selected", form.getCollectionDate());
    int total = 0;
    int count = 0;
    for (var i : catalog.items()) {
      Integer q = form.getQuantities().get(i.id());
      if (i.accepted() && q != null && q > 0) {
        total += i.feeYen() * q;
        count += q;
      }
    }
    model.addAttribute("totalYen", total);
    model.addAttribute("totalCount", count);
  }
}
