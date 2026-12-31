package jp.kakuu.bulkywaste.application;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import jp.kakuu.bulkywaste.domain.reservation.ItemLine;
import org.springframework.stereotype.Component;

/** メールの件名と本文（依頼書 5.1）。業務の変更と同じトランザクションで {@link MailOutbox} に積む。 */
@Component
public class Mails {

  private static final DateTimeFormatter DATE =
      DateTimeFormatter.ofPattern("yyyy年M月d日（E）", Locale.JAPANESE);
  private static final String SIGNATURE = "\n\n架空市 環境部 資源循環課\n（このメールは送信専用です）\n";

  private final MailOutbox outbox;

  public Mails(MailOutbox outbox) {
    this.outbox = outbox;
  }

  public static String yen(long amount) {
    return String.format("%,d円", amount);
  }

  static String itemsText(List<ItemLine> items) {
    var sb = new StringBuilder();
    for (ItemLine l : items) {
      sb.append("・").append(l.name()).append(" × ").append(l.quantity()).append("\n");
    }
    return sb.toString();
  }

  /** 申し込みを受けたとき：支払いの案内と確認画面の URL。 */
  public void applicationReceived(
      ReservationStore.Reservation r, List<ItemLine> items, String token) {
    String body =
        """
        %s 様

        粗大ごみの収集の申し込みを受け付けました。まだ確定していません。
        30 分以内に、下の確認画面からクレジットカードで手数料をお支払いください。支払いが済むと申し込みが確定します。

        受付番号：%s
        収集日：%s
        品目：
        %s手数料：%s

        確認画面（支払い・変更・取り消しはここから。ほかの人に教えないでください）：
        %s
        """
            .formatted(
                r.applicantName(),
                r.receptionNumber(),
                DATE.format(r.collectionDate()),
                itemsText(items),
                yen(ItemLine.totalYen(items)),
                MailOutbox.URL_PLACEHOLDER);
    outbox.enqueue(
        r.id(),
        MailKind.APPLICATION_RECEIVED,
        r.email(),
        "【架空市】粗大ごみの申し込みを受け付けました（支払いのご案内）",
        body + SIGNATURE,
        token);
  }

  /** 支払いが済んだとき：受付番号、収集日、出す場所、金額。 */
  public void paymentCompleted(ReservationStore.Reservation r, int amountYen) {
    String body =
        """
        %s 様

        手数料のお支払いを確かめました。申し込みが確定しました。

        受付番号：%s
        収集日：%s（朝 8 時 30 分までに出してください）
        出す場所：%s
        金額：%s
        """
            .formatted(
                r.applicantName(),
                r.receptionNumber(),
                DATE.format(r.collectionDate()),
                r.placement(),
                yen(amountYen));
    outbox.enqueue(
        r.id(),
        MailKind.PAYMENT_COMPLETED,
        r.email(),
        "【架空市】粗大ごみの申し込みが確定しました",
        body + SIGNATURE,
        null);
  }

  /** 変更したとき：変わった内容と返す金額。 */
  public void changed(ReservationStore.Reservation r, String change, int refundYen) {
    String body =
        """
        %s 様

        粗大ごみの申し込みを変更しました。

        受付番号：%s
        変わった内容：
        %s
        返す金額：%s%s
        """
            .formatted(
                r.applicantName(),
                r.receptionNumber(),
                change,
                yen(refundYen),
                refundYen > 0 ? "（カードへ返金します。返金が済んだら、もう一度お知らせします）" : "");
    outbox.enqueue(
        r.id(),
        MailKind.RESERVATION_CHANGED,
        r.email(),
        "【架空市】粗大ごみの申し込みを変更しました",
        body + SIGNATURE,
        null);
  }

  /** 取り消したとき：取り消した内容と返す金額。 */
  public void cancelled(ReservationStore.Reservation r, String why, int refundYen) {
    String body =
        """
        %s 様

        粗大ごみの申し込みを取り消しました。

        受付番号：%s
        収集日：%s
        理由：%s
        返す金額：%s%s
        """
            .formatted(
                r.applicantName(),
                r.receptionNumber(),
                DATE.format(r.collectionDate()),
                why,
                yen(refundYen),
                refundYen > 0 ? "（カードへ返金します。返金が済んだら、もう一度お知らせします）" : "");
    outbox.enqueue(
        r.id(),
        MailKind.RESERVATION_CANCELLED,
        r.email(),
        "【架空市】粗大ごみの申し込みを取り消しました",
        body + SIGNATURE,
        null);
  }

  /** 返金が済んだと確かめたとき（Q-6）。 */
  public void refundCompleted(ReservationStore.Reservation r, int amountYen, String reason) {
    String body =
        """
        %s 様

        カードへの返金が済みました。

        受付番号：%s
        返した金額：%s
        理由：%s
        """
            .formatted(r.applicantName(), r.receptionNumber(), yen(amountYen), reason);
    outbox.enqueue(
        r.id(), MailKind.REFUND_COMPLETED, r.email(), "【架空市】手数料を返金しました", body + SIGNATURE, null);
  }
}
