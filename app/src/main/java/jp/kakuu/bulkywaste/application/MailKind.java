package jp.kakuu.bulkywaste.application;

/** メールの種類（依頼書 5.1。DB の mail_message.kind と同じ値）。 */
public enum MailKind {
  APPLICATION_RECEIVED,
  PAYMENT_COMPLETED,
  RESERVATION_CHANGED,
  RESERVATION_CANCELLED,
  REFUND_COMPLETED
}
