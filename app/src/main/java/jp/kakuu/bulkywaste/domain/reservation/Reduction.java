package jp.kakuu.bulkywaste.domain.reservation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 品目を減らす変更（依頼書 3.2）。増やす・新しい品目を足す・1 個も減らさない・全部を 0 にする（取り消しを使う）は受けない。
 *
 * @param after 減らした後の行（0 個になった品目は含まない）
 * @param removedQuantity 減った個数（枠へ戻す）
 * @param refundYen 減った分の手数料
 */
public record Reduction(List<ItemLine> after, int removedQuantity, int refundYen) {

  public static Reduction of(List<ItemLine> current, Map<Integer, Integer> requested) {
    for (var e : requested.entrySet()) {
      boolean known = current.stream().anyMatch(l -> l.itemId() == e.getKey());
      if (!known || e.getValue() == null || e.getValue() < 0) {
        throw new RuleViolation(RuleViolation.Kind.INVALID_REDUCTION);
      }
    }
    var after = new ArrayList<ItemLine>();
    int removed = 0;
    int refund = 0;
    for (ItemLine line : current) {
      int newQuantity = requested.getOrDefault(line.itemId(), line.quantity());
      if (newQuantity > line.quantity()) {
        throw new RuleViolation(RuleViolation.Kind.INVALID_REDUCTION);
      }
      int diff = line.quantity() - newQuantity;
      removed += diff;
      refund += diff * line.unitFeeYen();
      if (newQuantity > 0) {
        after.add(new ItemLine(line.itemId(), line.name(), line.unitFeeYen(), newQuantity));
      }
    }
    if (removed == 0 || after.isEmpty()) {
      throw new RuleViolation(RuleViolation.Kind.INVALID_REDUCTION);
    }
    return new Reduction(List.copyOf(after), removed, refund);
  }
}
