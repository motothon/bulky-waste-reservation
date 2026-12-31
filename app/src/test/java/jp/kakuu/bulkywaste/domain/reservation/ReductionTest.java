package jp.kakuu.bulkywaste.domain.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

/** 品目を減らす（依頼書 3.2）。 */
class ReductionTest {

  static final List<ItemLine> CURRENT =
      List.of(new ItemLine(10, "自転車", 800, 2), new ItemLine(16, "たんす", 1200, 1));

  @Test
  void 減らした個数と_減った分の手数料を返す() {
    var r = Reduction.of(CURRENT, Map.of(10, 1));
    assertThat(r.removedQuantity()).isEqualTo(1);
    assertThat(r.refundYen()).isEqualTo(800);
    assertThat(r.after())
        .containsExactly(new ItemLine(10, "自転車", 800, 1), new ItemLine(16, "たんす", 1200, 1));
  }

  @Test
  void 品目を0個にすると行がなくなる() {
    var r = Reduction.of(CURRENT, Map.of(16, 0));
    assertThat(r.after()).containsExactly(new ItemLine(10, "自転車", 800, 2));
    assertThat(r.refundYen()).isEqualTo(1200);
  }

  @Test
  void 増やす_知らない品目_何も減らさない_全部0は受けない() {
    for (var req :
        List.of(
            Map.of(10, 3),
            Map.of(1, 1),
            Map.of(10, 2),
            Map.<Integer, Integer>of(),
            Map.of(10, 0, 16, 0),
            Map.of(10, -1))) {
      assertThatThrownBy(() -> Reduction.of(CURRENT, req))
          .as(req.toString())
          .isInstanceOfSatisfying(
              RuleViolation.class,
              e -> assertThat(e.kind()).isEqualTo(RuleViolation.Kind.INVALID_REDUCTION));
    }
  }

  /** どう減らしても、返す額の合計は最初の手数料を超えない（K-2）。 */
  @Property
  void 何回減らしても返す額の合計は最初の手数料を超えない(
      @ForAll @IntRange(min = 1, max = 5) int a,
      @ForAll @IntRange(min = 1, max = 5) int b,
      @ForAll @IntRange(min = 0, max = 9) int seed) {
    List<ItemLine> lines = List.of(new ItemLine(1, "いす", 400, a), new ItemLine(19, "食器棚", 2000, b));
    int paid = ItemLine.totalYen(lines);
    int refunded = 0;
    var rnd = new java.util.Random(seed);
    while (ItemLine.totalQuantity(lines) > 1) {
      var line = lines.get(rnd.nextInt(lines.size()));
      int newQ = rnd.nextInt(line.quantity());
      if (newQ == 0 && lines.size() == 1) {
        newQ = 1;
        if (line.quantity() == 1) break;
      }
      var r = Reduction.of(lines, Map.of(line.itemId(), newQ));
      refunded += r.refundYen();
      lines = r.after();
      assertThat(refunded + ItemLine.totalYen(lines)).isEqualTo(paid);
    }
    assertThat(refunded).isLessThanOrEqualTo(paid);
  }

  @Test
  void 一回の申し込みは合わせて1個から10個() {
    ItemLine.requireQuantityInRange(List.of(new ItemLine(1, "いす", 400, 10)));
    ItemLine.requireQuantityInRange(List.of(new ItemLine(1, "いす", 400, 1)));
    assertThatThrownBy(() ->
            ItemLine.requireQuantityInRange(
                List.of(new ItemLine(1, "いす", 400, 6), new ItemLine(2, "座いす", 400, 5))))
        .isInstanceOf(RuleViolation.class);
    assertThatThrownBy(() -> ItemLine.requireQuantityInRange(List.of()))
        .isInstanceOf(RuleViolation.class);
    assertThat(
            ItemLine.totalYen(
                List.of(new ItemLine(14, "テーブル", 1200, 2), new ItemLine(19, "食器棚", 2000, 1))))
        .isEqualTo(4400);
  }
}
