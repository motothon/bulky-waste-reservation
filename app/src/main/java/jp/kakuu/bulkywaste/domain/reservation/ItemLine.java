package jp.kakuu.bulkywaste.domain.reservation;

import java.util.List;

/** 申し込みの品目 1 行。単価は申し込んだときの表の金額（消費税の計算はしない。依頼書 4.2）。 */
public record ItemLine(int itemId, String name, int unitFeeYen, int quantity) {

  public static final int MAX_TOTAL_QUANTITY = 10;

  public ItemLine {
    if (unitFeeYen <= 0 || quantity < 1) {
      throw new IllegalArgumentException("unitFeeYen and quantity must be positive");
    }
  }

  public int subtotalYen() {
    return unitFeeYen * quantity;
  }

  public static int totalYen(List<ItemLine> lines) {
    return lines.stream().mapToInt(ItemLine::subtotalYen).sum();
  }

  public static int totalQuantity(List<ItemLine> lines) {
    return lines.stream().mapToInt(ItemLine::quantity).sum();
  }

  /** 1 回の申し込みは合わせて 1〜10 個（依頼書 3.1）。 */
  public static void requireQuantityInRange(List<ItemLine> lines) {
    int total = totalQuantity(lines);
    if (total < 1 || total > MAX_TOTAL_QUANTITY) {
      throw new RuleViolation(RuleViolation.Kind.ITEM_COUNT_OUT_OF_RANGE);
    }
  }
}
