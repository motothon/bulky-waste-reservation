package jp.kakuu.bulkywaste.infra;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 通知の X-Signature（本文の HMAC-SHA256 の 16 進数。別紙4）。届いたバイト列そのものを検査する。 */
public final class WebhookSignature {

  private final byte[] key;

  public WebhookSignature(String secret) {
    if (secret == null || secret.isBlank()) {
      throw new IllegalStateException("PAYMENT_WEBHOOK_SECRET が未設定です");
    }
    this.key = secret.getBytes(StandardCharsets.UTF_8);
  }

  public String sign(byte[] body) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return HexFormat.of().formatHex(mac.doFinal(body));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** 大文字・小文字の 16 進数どちらも受ける。比較は時間が一定になる方法で行う。 */
  public boolean verify(byte[] body, String signature) {
    if (signature == null || !signature.trim().matches("[0-9a-fA-F]{64}")) {
      return false;
    }
    byte[] expected = HexFormat.of().parseHex(sign(body));
    byte[] actual = HexFormat.of().parseHex(signature.trim().toLowerCase());
    return MessageDigest.isEqual(expected, actual);
  }
}
