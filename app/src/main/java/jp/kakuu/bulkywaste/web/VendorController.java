package jp.kakuu.bulkywaste.web;

import jakarta.servlet.http.HttpServletResponse;
import java.security.Principal;
import java.time.Clock;
import jp.kakuu.bulkywaste.application.ReservationCommands;
import jp.kakuu.bulkywaste.application.ScreenQueries;
import jp.kakuu.bulkywaste.domain.reservation.RuleViolation;
import jp.kakuu.bulkywaste.domain.time.JapanTime;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** 収集リスト（業者。依頼書 3.5）。自社の地区の分だけ。メールアドレスと金額は出さない。 */
@Controller
public class VendorController {

  private final ScreenQueries queries;
  private final ReservationCommands commands;
  private final CurrentUser currentUser;
  private final Clock clock;

  public VendorController(
      ScreenQueries queries, ReservationCommands commands, CurrentUser currentUser, Clock clock) {
    this.queries = queries;
    this.commands = commands;
    this.currentUser = currentUser;
    this.clock = clock;
  }

  @GetMapping("/vendor/collections")
  public String list(Principal principal, Model model) {
    var user = currentUser.of(principal);
    int district = queries.vendorDistrict(user.id()).orElseThrow();
    model.addAttribute("user", user);
    model.addAttribute("rows", queries.collections(district));
    model.addAttribute("today", JapanTime.dateOf(clock.instant()));
    model.addAttribute("results", ReservationCommands.CollectionResult.values());
    return "vendor/collections";
  }

  @PostMapping("/vendor/collections/{id}/result")
  public String result(
      @PathVariable long id,
      @RequestParam ReservationCommands.CollectionResult result,
      Principal principal,
      Model model,
      HttpServletResponse response,
      RedirectAttributes flash) {
    var user = currentUser.of(principal);
    int district = queries.vendorDistrict(user.id()).orElseThrow();
    try {
      // ほかの地区の申し込みは「見つからない」にする（あるかどうかも教えない）
      commands.recordCollectionResult(id, district, result, user.actor());
      flash.addFlashAttribute("notice", "登録しました");
      return "redirect:/vendor/collections";
    } catch (RuleViolation e) {
      response.setStatus(
          e.kind().conflict()
              ? HttpStatus.CONFLICT.value()
              : HttpStatus.UNPROCESSABLE_CONTENT.value());
      model.addAttribute("ruleError", e.getMessage());
      return list(principal, model);
    }
  }
}
