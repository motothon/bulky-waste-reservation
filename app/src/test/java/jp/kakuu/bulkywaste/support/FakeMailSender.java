package jp.kakuu.bulkywaste.support;

import jakarta.mail.internet.MimeMessage;
import java.util.ArrayList;
import java.util.List;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessagePreparator;

/** 送ったメールを試験から読む。送信失敗も選んで起こせる（本物の SMTP の形は MailpitContractTest）。 */
public final class FakeMailSender implements JavaMailSender {

  private final List<SimpleMailMessage> sent = new ArrayList<>();
  private volatile boolean failing;

  public synchronized void reset() {
    sent.clear();
    failing = false;
  }

  public void failing(boolean value) {
    failing = value;
  }

  public synchronized List<SimpleMailMessage> sent() {
    return List.copyOf(sent);
  }

  @Override
  public synchronized void send(SimpleMailMessage... messages) {
    if (failing) {
      throw new MailSendException("試験: 451 送れない");
    }
    sent.addAll(List.of(messages));
  }

  @Override
  public MimeMessage createMimeMessage() {
    throw new UnsupportedOperationException();
  }

  @Override
  public MimeMessage createMimeMessage(java.io.InputStream contentStream) {
    throw new UnsupportedOperationException();
  }

  @Override
  public void send(MimeMessage... mimeMessages) {
    throw new UnsupportedOperationException();
  }

  @Override
  public void send(MimeMessagePreparator... mimeMessagePreparators) {
    throw new UnsupportedOperationException();
  }
}
