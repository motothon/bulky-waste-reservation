package jp.kakuu.bulkywaste.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 確認画面の URL に入れる、推測できない値（依頼書 6 章）。256 ビットの乱数を URL 用の Base64 にする。
 *
 * <p>DB には SHA-256 だけを残す（DB が漏れても URL を組み立てられない）。
 */
public final class AccessToken {

  private static final SecureRandom RANDOM = new SecureRandom();
  private static final int BYTES = 32;

  private AccessToken() {}

  public static String generate() {
    byte[] bytes = new byte[BYTES];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  public static byte[] hash(String token) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** 形が合わない値は DB を引かずに「見つからない」にする。 */
  public static boolean looksValid(String token) {
    return token != null && token.matches("[A-Za-z0-9_-]{43}");
  }
}
