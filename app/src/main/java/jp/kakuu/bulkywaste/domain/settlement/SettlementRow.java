package jp.kakuu.bulkywaste.domain.settlement;

import java.time.LocalDate;

/** 会計課へ渡す CSV の 1 行（別紙3）。件数は取引の数（Q-8）。 */
public record SettlementRow(
    LocalDate date,
    String districtName,
    int paymentCount,
    long paymentYen,
    int refundCount,
    long refundYen) {

  public long netYen() {
    return paymentYen - refundYen;
  }
}
