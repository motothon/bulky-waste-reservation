package jp.kakuu.bulkywaste.application;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import jp.kakuu.bulkywaste.application.ReservationStore.Payment;
import jp.kakuu.bulkywaste.application.ReservationStore.PaymentStatus;
import jp.kakuu.bulkywaste.application.ReservationStore.Reservation;
import jp.kakuu.bulkywaste.domain.reservation.CancelReason;
import jp.kakuu.bulkywaste.domain.reservation.ChangeRules;
import jp.kakuu.bulkywaste.domain.reservation.CollectionRules;
import jp.kakuu.bulkywaste.domain.reservation.ItemLine;
import jp.kakuu.bulkywaste.domain.reservation.Reduction;
import jp.kakuu.bulkywaste.domain.reservation.RefundReason;
import jp.kakuu.bulkywaste.domain.reservation.ReservationStatus;
import jp.kakuu.bulkywaste.domain.reservation.RuleViolation;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 申し込み・変更・取り消し・職員の返金・収集の結果。どれも申し込みの行を押さえてから決まりを確かめる。 */
@Service
public class ReservationCommands {

  /** 申し込みの入力（画面の層で形を確かめた後の値）。 */
  public record Application(
      int townId,
      LocalDate collectionDate,
      Map<Integer, Integer> quantities,
      String applicantName,
      String addressLine,
      String phone,
      String email,
      String placement) {}

  public record Created(long reservationId, String receptionNumber, String token) {}

  public enum CollectionResult {
    COLLECTED("収集した"),
    NOT_PUT_OUT("出ていなかった");

    private final String label;

    CollectionResult(String label) {
      this.label = label;
    }

    public String label() {
      return label;
    }
  }

  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");

  private final JdbcClient jdbc;
  private final Clock clock;
  private final ReservationStore store;
  private final Slots slots;
  private final ChangeRules rules;
  private final Catalog catalog;
  private final RefundService refunds;
  private final AuditLog audit;
  private final Mails mails;
  private final MailOutbox outbox;
  private final AppProperties properties;

  public ReservationCommands(
      JdbcClient jdbc,
      Clock clock,
      ReservationStore store,
      Slots slots,
      ChangeRules rules,
      Catalog catalog,
      RefundService refunds,
      AuditLog audit,
      Mails mails,
      MailOutbox outbox,
      AppProperties properties) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.store = store;
    this.slots = slots;
    this.rules = rules;
    this.catalog = catalog;
    this.refunds = refunds;
    this.audit = audit;
    this.mails = mails;
    this.outbox = outbox;
    this.properties = properties;
  }

  /** 新しい申し込み。インターネットも電話の代理入力も同じ枠を使う（依頼書 4.1）。 */
  @Transactional
  public Created apply(Application a, Actor actor) {
    Instant now = clock.instant();
    rules.requireApplicable(a.collectionDate(), now);
    var town =
        catalog
            .town(a.townId())
            .orElseThrow(() -> new RuleViolation(RuleViolation.Kind.DATE_NOT_SELECTABLE));
    List<ItemLine> lines = lines(a.quantities());
    ItemLine.requireQuantityInRange(lines);
    int quantity = ItemLine.totalQuantity(lines);
    if (!slots.acquire(town.districtId(), a.collectionDate(), quantity)) {
      boolean exists =
          jdbc.sql(
                      "SELECT count(*) FROM collection_slot WHERE district_id = :d AND collection_date = :date")
                  .param("d", town.districtId())
                  .param("date", a.collectionDate())
                  .query(Long.class)
                  .single()
              > 0;
      throw new RuleViolation(
          exists ? RuleViolation.Kind.SLOT_FULL : RuleViolation.Kind.DATE_NOT_SELECTABLE);
    }
    long seq = jdbc.sql("SELECT nextval('reception_number_seq')").query(Long.class).single();
    String receptionNumber = String.format("27-%06d", seq);
    String token = AccessToken.generate();
    long id =
        jdbc.sql(
                """
                INSERT INTO reservation (reception_number, access_token_hash, district_id, town_id, collection_date,
                  status, hold_expires_at, channel, entered_by_user_id, applicant_name, address_line, phone, email,
                  placement, created_at, updated_at)
                VALUES (:no, :tok, :d, :t, :date, 'AWAITING_PAYMENT', :hold, :channel, :staff, :name, :addr, :phone,
                  :email, :placement, :now, :now)
                RETURNING id
                """)
            .param("no", receptionNumber)
            .param("tok", AccessToken.hash(token))
            .param("d", town.districtId())
            .param("t", town.id())
            .param("date", a.collectionDate())
            .param("hold", Db.ts(now.plus(properties.holdDuration())))
            .param("channel", actor.isStaff() ? "PHONE" : "ONLINE")
            .param("staff", actor.isStaff() ? actor.userId() : null)
            .param("name", a.applicantName())
            .param("addr", a.addressLine())
            .param("phone", a.phone())
            .param("email", a.email())
            .param("placement", a.placement())
            .param("now", Db.ts(now))
            .query(Long.class)
            .single();
    for (ItemLine l : lines) {
      jdbc.sql(
              "INSERT INTO reservation_item (reservation_id, item_id, quantity, unit_fee_yen) VALUES (:r, :i, :q, :fee)")
          .param("r", id)
          .param("i", l.itemId())
          .param("q", l.quantity())
          .param("fee", l.unitFeeYen())
          .update();
    }
    audit.record(
        actor,
        "RESERVATION_CREATED",
        "RESERVATION",
        id,
        Map.of(
            "reception_number", receptionNumber,
            "collection_date", DATE.format(a.collectionDate()),
            "items", itemsDetail(lines),
            "amount_yen", ItemLine.totalYen(lines)));
    Reservation r = store.find(id).orElseThrow();
    mails.applicationReceived(r, lines, token);
    return new Created(id, receptionNumber, token);
  }

  private List<ItemLine> lines(Map<Integer, Integer> quantities) {
    var byId = new HashMap<Integer, Catalog.Item>();
    catalog.items().forEach(i -> byId.put(i.id(), i));
    var lines = new ArrayList<ItemLine>();
    for (var e : quantities.entrySet()) {
      if (e.getValue() == null || e.getValue() == 0) {
        continue;
      }
      var item = byId.get(e.getKey());
      if (item == null || !item.accepted()) {
        throw new RuleViolation(RuleViolation.Kind.ITEM_NOT_ACCEPTED);
      }
      if (e.getValue() < 0 || e.getValue() > ItemLine.MAX_TOTAL_QUANTITY) {
        throw new RuleViolation(RuleViolation.Kind.ITEM_COUNT_OUT_OF_RANGE);
      }
      lines.add(new ItemLine(item.id(), item.name(), item.feeYen(), e.getValue()));
    }
    lines.sort((x, y) -> Integer.compare(x.itemId(), y.itemId()));
    return lines;
  }

  /** 品目を減らす（依頼書 3.2）。確定済みなら減った分を返金する。支払い待ちなら今の支払いを無効にし、払い直してもらう。 */
  @Transactional
  public int reduceItems(long reservationId, Map<Integer, Integer> requested, Actor actor) {
    Reservation r = store.lock(reservationId).orElseThrow();
    rules.requireChangeable(r.status(), r.collectionDate(), clock.instant());
    List<ItemLine> before = store.items(reservationId);
    Reduction reduction = Reduction.of(before, requested);
    for (ItemLine l : before) {
      int newQuantity = requested.getOrDefault(l.itemId(), l.quantity());
      if (newQuantity == 0) {
        jdbc.sql("DELETE FROM reservation_item WHERE reservation_id = :r AND item_id = :i")
            .param("r", reservationId)
            .param("i", l.itemId())
            .update();
      } else if (newQuantity != l.quantity()) {
        jdbc.sql(
                "UPDATE reservation_item SET quantity = :q WHERE reservation_id = :r AND item_id = :i")
            .param("q", newQuantity)
            .param("r", reservationId)
            .param("i", l.itemId())
            .update();
      }
    }
    slots.release(r.districtId(), r.collectionDate(), 0, reduction.removedQuantity());
    int refundYen = 0;
    if (r.status() == ReservationStatus.CONFIRMED) {
      Payment paid = paidCurrent(reservationId);
      refundYen = Math.min(reduction.refundYen(), paid.refundableYen());
      if (refundYen > 0) {
        refunds.request(paid, refundYen, RefundReason.REDUCTION, null, actor);
      }
    } else {
      invalidatePendingPayment(reservationId);
    }
    touch(reservationId);
    audit.record(
        actor,
        "ITEMS_REDUCED",
        "RESERVATION",
        reservationId,
        Map.of(
            "before", itemsDetail(before),
            "after", itemsDetail(reduction.after()),
            "refund_yen", refundYen));
    mails.changed(
        r,
        "品目を減らしました\n変更前：\n"
            + Mails.itemsText(before)
            + "変更後：\n"
            + Mails.itemsText(reduction.after()),
        refundYen);
    return refundYen;
  }

  /** 収集日を変える。新しい日が取れなければ元の日のまま（トランザクションごと戻す。依頼書 3.2）。 */
  @Transactional
  public void changeDate(long reservationId, LocalDate newDate, Actor actor) {
    Reservation r = store.lock(reservationId).orElseThrow();
    Instant now = clock.instant();
    rules.requireChangeable(r.status(), r.collectionDate(), now);
    rules.requireNewDateSelectable(r.collectionDate(), newDate, now);
    int quantity = ItemLine.totalQuantity(store.items(reservationId));
    // 2 つの枠の行は日付の順に更新する（入れ替えの変更が同時に来てもデッドロックしない）
    if (newDate.isBefore(r.collectionDate())) {
      acquireOrThrow(r.districtId(), newDate, quantity);
      slots.release(r.districtId(), r.collectionDate(), 1, quantity);
    } else {
      slots.release(r.districtId(), r.collectionDate(), 1, quantity);
      acquireOrThrow(r.districtId(), newDate, quantity);
    }
    jdbc.sql("UPDATE reservation SET collection_date = :d, updated_at = :now WHERE id = :id")
        .param("d", newDate)
        .param("now", Db.ts(now))
        .param("id", reservationId)
        .update();
    audit.record(
        actor,
        "COLLECTION_DATE_CHANGED",
        "RESERVATION",
        reservationId,
        Map.of("before", DATE.format(r.collectionDate()), "after", DATE.format(newDate)));
    mails.changed(
        r, "収集日を変えました：" + DATE.format(r.collectionDate()) + " → " + DATE.format(newDate), 0);
  }

  private void acquireOrThrow(int districtId, LocalDate date, int quantity) {
    if (!slots.acquire(districtId, date, quantity)) {
      throw new RuleViolation(RuleViolation.Kind.SLOT_FULL);
    }
  }

  /** 全部を取り消す。枠はすぐに戻し、確定済みなら残りの全額を返金する（依頼書 4.1・4.2）。 */
  @Transactional
  public int cancel(long reservationId, Actor actor) {
    Reservation r = store.lock(reservationId).orElseThrow();
    Instant now = clock.instant();
    rules.requireChangeable(r.status(), r.collectionDate(), now);
    List<ItemLine> items = store.items(reservationId);
    slots.release(r.districtId(), r.collectionDate(), 1, ItemLine.totalQuantity(items));
    CancelReason reason = actor.isStaff() ? CancelReason.STAFF : CancelReason.RESIDENT;
    jdbc.sql(
            """
            UPDATE reservation SET status = 'CANCELLED', cancel_reason = :reason, cancelled_at = :now,
              hold_expires_at = NULL, updated_at = :now WHERE id = :id
            """)
        .param("reason", reason.name())
        .param("now", Db.ts(now))
        .param("id", reservationId)
        .update();
    int refundYen = 0;
    if (r.status() == ReservationStatus.CONFIRMED) {
      Payment paid = paidCurrent(reservationId);
      refundYen = Math.min(ItemLine.totalYen(items), paid.refundableYen());
      if (refundYen > 0) {
        refunds.request(paid, refundYen, RefundReason.CANCELLATION, null, actor);
      }
    } else {
      invalidatePendingPayment(reservationId);
    }
    audit.record(
        actor,
        "RESERVATION_CANCELLED",
        "RESERVATION",
        reservationId,
        Map.of("from", r.status().name(), "reason", reason.name(), "refund_yen", refundYen));
    mails.cancelled(r, reason.label(), refundYen);
    return refundYen;
  }

  /** 職員の返金（締め切りの後でもよい。金額と理由が要る。依頼書 3.4）。 */
  @Transactional
  public void staffRefund(long reservationId, int amountYen, String note, Actor staff) {
    if (!staff.isStaff()) {
      throw new IllegalArgumentException("職員だけが返金できます");
    }
    store.lock(reservationId).orElseThrow();
    Payment paid =
        store.payments(reservationId).stream()
            .filter(p -> p.current() && p.status() == PaymentStatus.SUCCEEDED)
            .findFirst()
            .orElseThrow(() -> new RuleViolation(RuleViolation.Kind.NO_REFUNDABLE_PAYMENT));
    if (amountYen < 1 || amountYen > paid.refundableYen()) {
      throw new RuleViolation(RuleViolation.Kind.REFUND_EXCEEDS_PAID);
    }
    refunds.request(paid, amountYen, RefundReason.STAFF_DISCRETION, note, staff);
    touch(reservationId);
  }

  /** 職員が印を確かめた。 */
  @Transactional
  public void clearAttention(long reservationId, Actor staff) {
    Reservation r = store.lock(reservationId).orElseThrow();
    jdbc.sql("UPDATE reservation SET needs_attention = false, attention_note = NULL WHERE id = :id")
        .param("id", reservationId)
        .update();
    audit.record(
        staff,
        "ATTENTION_CLEARED",
        "RESERVATION",
        reservationId,
        Map.of("note", r.attentionNote() == null ? "" : r.attentionNote()));
  }

  /** 送れなかったメールを送り直す。確認画面の URL の入ったメールは URL を作り直す（前の URL は使えなくなる）。 */
  @Transactional
  public void resendMail(long reservationId, long mailId, Actor staff) {
    Reservation r = store.lock(reservationId).orElseThrow();
    long owner =
        jdbc.sql("SELECT reservation_id FROM mail_message WHERE id = :id")
            .param("id", mailId)
            .query(Long.class)
            .optional()
            .orElseThrow(() -> new RuleViolation(RuleViolation.Kind.NOT_CHANGEABLE));
    if (owner != reservationId) {
      throw new RuleViolation(RuleViolation.Kind.NOT_CHANGEABLE);
    }
    if (outbox.containsConfirmationUrl(mailId)) {
      // URL は記録に残していないので、新しい URL を作って同じ種類のメールを 1 通足す（前の URL は使えなくなる）
      String token = AccessToken.generate();
      jdbc.sql("UPDATE reservation SET access_token_hash = :h, updated_at = :now WHERE id = :id")
          .param("h", AccessToken.hash(token))
          .param("now", Db.ts(clock.instant()))
          .param("id", reservationId)
          .update();
      mails.applicationReceived(r, store.items(reservationId), token);
    } else {
      outbox.resendStored(mailId);
    }
    audit.record(staff, "MAIL_RESENT", "RESERVATION", reservationId, Map.of("mail_id", mailId));
  }

  /** 業者の収集の結果。自社の地区の確定済みの申し込みだけ、収集日の当日のうちなら直せる（依頼書 3.5、U-13）。 */
  @Transactional
  public void recordCollectionResult(
      long reservationId, int vendorDistrictId, CollectionResult result, Actor vendor) {
    Reservation r =
        store
            .lock(reservationId)
            .filter(x -> x.districtId() == vendorDistrictId)
            .orElseThrow(() -> new java.util.NoSuchElementException("reservation"));
    if (r.status() != ReservationStatus.CONFIRMED) {
      throw new RuleViolation(RuleViolation.Kind.NOT_COLLECTION_TARGET);
    }
    Instant now = clock.instant();
    CollectionRules.requireCollectionDay(r.collectionDate(), now);
    jdbc.sql(
            """
            UPDATE reservation SET collection_result = :res, collection_result_at = :now,
              collection_result_by = :by, updated_at = :now WHERE id = :id
            """)
        .param("res", result.name())
        .param("now", Db.ts(now))
        .param("by", vendor.userId())
        .param("id", reservationId)
        .update();
    var detail = new HashMap<String, Object>();
    detail.put("before", r.collectionResult());
    detail.put("after", result.name());
    audit.record(vendor, "COLLECTION_RESULT_RECORDED", "RESERVATION", reservationId, detail);
  }

  private Payment paidCurrent(long reservationId) {
    return store
        .currentPayment(reservationId)
        .filter(p -> p.status() == PaymentStatus.SUCCEEDED)
        .orElseThrow(() -> new IllegalStateException("確定済みなのに支払い済みの支払いがありません: " + reservationId));
  }

  private void invalidatePendingPayment(long reservationId) {
    jdbc.sql(
            "UPDATE payment SET is_current = false WHERE reservation_id = :r AND is_current AND status <> 'SUCCEEDED'")
        .param("r", reservationId)
        .update();
  }

  private void touch(long reservationId) {
    jdbc.sql("UPDATE reservation SET updated_at = :now WHERE id = :id")
        .param("now", Db.ts(clock.instant()))
        .param("id", reservationId)
        .update();
  }

  private static List<Map<String, Object>> itemsDetail(List<ItemLine> lines) {
    return lines.stream()
        .map(l ->
            Map.<String, Object>of(
                "item_id", l.itemId(), "name", l.name(), "quantity", l.quantity()))
        .toList();
  }
}
