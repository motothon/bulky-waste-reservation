package jp.kakuu.bulkywaste.web;

/** 画面からの入力の形が崩れている（400）。 */
public class BadRequest extends RuntimeException {
  public BadRequest(String message) {
    super(message);
  }
}
