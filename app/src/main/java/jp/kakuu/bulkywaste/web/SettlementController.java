package jp.kakuu.bulkywaste.web;

import java.time.LocalDate;
import jp.kakuu.bulkywaste.application.SettlementService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** 夜の集計の CSV を職員が受け取る（会計課へは職員が手で渡す。依頼書 5.2・7 章）。 */
@Controller
public class SettlementController {

  private final SettlementService settlements;

  public SettlementController(SettlementService settlements) {
    this.settlements = settlements;
  }

  @GetMapping("/staff/settlements")
  public String list(Model model) {
    model.addAttribute("dates", settlements.generatedDates());
    return "staff/settlements";
  }

  /** まだ作っていない日を今すぐ作る（夜に動かなかったときなど）。作った日の数字は変わらない。 */
  @PostMapping("/staff/settlements/run")
  public String run(RedirectAttributes flash) {
    var made = settlements.catchUp();
    flash.addFlashAttribute(
        "notice", made.isEmpty() ? "作るべき日はありませんでした" : made.size() + " 日分を作りました");
    return "redirect:/staff/settlements";
  }

  @GetMapping("/staff/settlements/{date}.csv")
  public ResponseEntity<byte[]> csv(
      @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
    var rows = settlements.rows(date);
    if (rows.isEmpty()) {
      throw new java.util.NoSuchElementException("settlement " + date);
    }
    return ResponseEntity.ok()
        .contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment()
                .filename("settlement-" + date + ".csv")
                .build()
                .toString())
        .body(SettlementService.csv(rows));
  }
}
