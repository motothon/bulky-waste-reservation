package jp.kakuu.bulkywaste.application;

import java.time.Clock;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/**
 * メールは業務の変更と同じトランザクションで記録し、コミットした後に送る。送れなくても業務は取り消さず、 FAILED を残して職員の画面に「メール未送信」と出す（依頼書 5.1）。
 *
 * <p>確認画面の URL は記録の本文には入れない（DB に URL を残さない）。送るときだけ本文に差し込む。
 */
@Component
public class MailOutbox {

  static final String URL_PLACEHOLDER = "{{CONFIRMATION_URL}}";
  static final String URL_REDACTED = "（確認画面の URL。記録には残していません）";

  private static final Logger log = LoggerFactory.getLogger(MailOutbox.class);

  private final JdbcClient jdbc;
  private final Clock clock;
  private final JavaMailSender sender;
  private final AppProperties properties;
  private final AfterCommit afterCommit;
  private final AuditLog audit;

  public MailOutbox(
      JdbcClient jdbc,
      Clock clock,
      JavaMailSender sender,
      AppProperties properties,
      AfterCommit afterCommit,
      AuditLog audit) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.sender = sender;
    this.properties = properties;
    this.afterCommit = afterCommit;
    this.audit = audit;
  }

  /** 本文の {@link #URL_PLACEHOLDER} は、送るときに {@code token} の確認画面 URL に置き換える。 */
  public long enqueue(
      long reservationId, MailKind kind, String to, String subject, String body, String token) {
    long id =
        jdbc.sql(
                """
                INSERT INTO mail_message (reservation_id, kind, to_address, subject, body, status, created_at)
                VALUES (:r, :kind, :to, :subject, :body, 'PENDING', :at) RETURNING id
                """)
            .param("r", reservationId)
            .param("kind", kind.name())
            .param("to", to)
            .param("subject", subject)
            .param("body", body.replace(URL_PLACEHOLDER, URL_REDACTED))
            .param("at", Db.ts(clock.instant()))
            .query(Long.class)
            .single();
    String actualBody =
        token == null ? body : body.replace(URL_PLACEHOLDER, properties.confirmationUrl(token));
    afterCommit.run(() -> send(id, actualBody));
    return id;
  }

  /** 1 回送る。送れたら SENT、送れなければ FAILED と理由を残す。 */
  public void send(long mailId, String body) {
    var row =
        jdbc.sql(
                "SELECT reservation_id, to_address, subject, status FROM mail_message WHERE id = :id")
            .param("id", mailId)
            .query()
            .singleRow();
    if ("SENT".equals(row.get("status"))) {
      return;
    }
    var message = new SimpleMailMessage();
    message.setFrom(properties.mailFrom());
    message.setTo((String) row.get("to_address"));
    message.setSubject((String) row.get("subject"));
    message.setText(body);
    var now = Db.ts(clock.instant());
    try {
      sender.send(message);
      jdbc.sql(
              "UPDATE mail_message SET status = 'SENT', sent_at = :at, last_attempt_at = :at,"
                  + " last_error = NULL WHERE id = :id")
          .param("at", now)
          .param("id", mailId)
          .update();
    } catch (MailException e) {
      log.warn("メールを送れませんでした mail_id={}", mailId, e);
      String error = e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
      jdbc.sql(
              "UPDATE mail_message SET status = 'FAILED', last_attempt_at = :at, last_error = :err"
                  + " WHERE id = :id")
          .param("at", now)
          .param("err", error.length() > 500 ? error.substring(0, 500) : error)
          .param("id", mailId)
          .update();
      audit.record(
          Actor.SYSTEM,
          "MAIL_FAILED",
          "RESERVATION",
          row.get("reservation_id"),
          Map.of(
              "mail_id", mailId, "error", error.length() > 200 ? error.substring(0, 200) : error));
    }
  }

  /** 記録の本文のまま送り直す（URL の入ったメールは、呼ぶ側が新しい URL で作り直す）。 */
  public void resendStored(long mailId) {
    String body =
        jdbc.sql("SELECT body FROM mail_message WHERE id = :id")
            .param("id", mailId)
            .query(String.class)
            .single();
    afterCommit.run(() -> send(mailId, body));
  }

  /** 確認画面の URL を入れて送ったメールか（送り直すときは URL を作り直す）。 */
  public boolean containsConfirmationUrl(long mailId) {
    return jdbc.sql("SELECT body FROM mail_message WHERE id = :id")
        .param("id", mailId)
        .query(String.class)
        .single()
        .contains(URL_REDACTED);
  }
}
