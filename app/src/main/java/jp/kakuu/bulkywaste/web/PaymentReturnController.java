package jp.kakuu.bulkywaste.web;

import jakarta.servlet.http.HttpSession;
import jp.kakuu.bulkywaste.application.PaymentService;
import jp.kakuu.bulkywaste.application.ReservationStore;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 決済会社の画面からの戻り先。決済会社へ渡す return_url には確認画面の URL を入れない（推測できない値を外へ出さない）。
 *
 * <p>戻ってきたら照会して結果を反映し、同じブラウザで確認画面を開いていればそこへ戻す。それ以外のブラウザには、個人の情報を出さない案内だけを出す。
 */
@Controller
public class PaymentReturnController {

  private final ReservationStore store;
  private final PaymentService payments;

  public PaymentReturnController(ReservationStore store, PaymentService payments) {
    this.store = store;
    this.payments = payments;
  }

  @GetMapping("/payment-return")
  public String back(
      @RequestParam(required = false) String order, HttpSession session, Model model) {
    var payment =
        order == null || order.length() > 64 ? null : store.paymentByOrderId(order).orElse(null);
    if (payment != null) {
      if (payment.status() == ReservationStore.PaymentStatus.PENDING) {
        payments.reconcile(payment.providerPaymentId());
      }
      String token = ReservationPageController.remembered(session, payment.reservationId());
      if (token != null) {
        return "redirect:/r/" + token;
      }
    }
    return "payment-return";
  }
}
