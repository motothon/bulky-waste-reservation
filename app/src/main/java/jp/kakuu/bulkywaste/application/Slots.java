package jp.kakuu.bulkywaste.application;

import java.time.LocalDate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 地区と収集日ごとの枠（30 件・60 個。依頼書 4.1）。条件付きの UPDATE で増やし、0 行なら満杯（PR #1 の実験記録 1 の C）。
 *
 * <p>上限は DB の CHECK でも止まる。同じ枠の行への更新は行の鍵で直列になるので、同時の申し込みでも超えない。
 */
@Component
public class Slots {

  public static final int MAX_COUNT = 30;
  public static final int MAX_ITEMS = 60;

  private final JdbcClient jdbc;

  public Slots(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** 1 件・{@code items} 個を押さえる。押さえられたら true。 */
  public boolean acquire(int districtId, LocalDate date, int items) {
    return jdbc.sql(
                """
                UPDATE collection_slot
                SET reserved_count = reserved_count + 1, reserved_items = reserved_items + :items
                WHERE district_id = :d AND collection_date = :date
                  AND reserved_count + 1 <= :maxCount AND reserved_items + :items <= :maxItems
                """)
            .param("items", items)
            .param("d", districtId)
            .param("date", date)
            .param("maxCount", MAX_COUNT)
            .param("maxItems", MAX_ITEMS)
            .update()
        == 1;
  }

  public void release(int districtId, LocalDate date, int count, int items) {
    int updated =
        jdbc.sql(
                """
                UPDATE collection_slot
                SET reserved_count = reserved_count - :count, reserved_items = reserved_items - :items
                WHERE district_id = :d AND collection_date = :date
                """)
            .param("count", count)
            .param("items", items)
            .param("d", districtId)
            .param("date", date)
            .update();
    if (updated != 1) {
      throw new IllegalStateException("枠の行がありません: " + districtId + " " + date);
    }
  }
}
