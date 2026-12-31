package jp.kakuu.bulkywaste.web;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import jp.kakuu.bulkywaste.application.ReservationCommands;
import org.springframework.format.annotation.DateTimeFormat;

/** 申し込みの画面の入力（住民と、電話を受けた職員が同じ形で入れる。依頼書 3.1）。形はここで確かめる。 */
public class ApplicationForm {

  @NotNull(message = "町名を選んでください")
  private Integer townId;

  @NotNull(message = "収集日を選んでください")
  @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
  private LocalDate collectionDate;

  /** 品目 ID → 個数。0 や空は「選ばない」。 */
  private Map<Integer, Integer> quantities = new LinkedHashMap<>();

  @NotBlank(message = "氏名を入れてください")
  @Size(max = 100, message = "氏名は 100 文字までです")
  private String applicantName;

  @NotBlank(message = "番地を入れてください")
  @Size(max = 200, message = "番地は 200 文字までです")
  private String addressLine;

  @NotBlank(message = "電話番号を入れてください")
  @Pattern(regexp = "^[0-9０-９+\\-－() ]{10,20}$", message = "電話番号は数字とハイフンで 10〜20 文字です")
  private String phone;

  @NotBlank(message = "メールアドレスを入れてください（支払いの案内と確認画面の URL を送ります）")
  @Email(message = "メールアドレスの形が正しくありません")
  @Size(max = 254, message = "メールアドレスが長すぎます")
  private String email;

  @NotBlank(message = "出す場所を入れてください")
  @Size(max = 200, message = "出す場所は 200 文字までです")
  private String placement;

  public ReservationCommands.Application toApplication() {
    var q = new LinkedHashMap<Integer, Integer>();
    quantities.forEach((k, v) -> {
      if (k != null && v != null && v != 0) {
        q.put(k, v);
      }
    });
    return new ReservationCommands.Application(
        townId,
        collectionDate,
        q,
        applicantName.strip(),
        addressLine.strip(),
        phone.strip(),
        email.strip(),
        placement.strip());
  }

  public Integer getTownId() {
    return townId;
  }

  public void setTownId(Integer townId) {
    this.townId = townId;
  }

  public LocalDate getCollectionDate() {
    return collectionDate;
  }

  public void setCollectionDate(LocalDate collectionDate) {
    this.collectionDate = collectionDate;
  }

  public Map<Integer, Integer> getQuantities() {
    return quantities;
  }

  public void setQuantities(Map<Integer, Integer> quantities) {
    this.quantities = quantities;
  }

  public String getApplicantName() {
    return applicantName;
  }

  public void setApplicantName(String applicantName) {
    this.applicantName = applicantName;
  }

  public String getAddressLine() {
    return addressLine;
  }

  public void setAddressLine(String addressLine) {
    this.addressLine = addressLine;
  }

  public String getPhone() {
    return phone;
  }

  public void setPhone(String phone) {
    this.phone = phone;
  }

  public String getEmail() {
    return email;
  }

  public void setEmail(String email) {
    this.email = email;
  }

  public String getPlacement() {
    return placement;
  }

  public void setPlacement(String placement) {
    this.placement = placement;
  }
}
