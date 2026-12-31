package jp.kakuu.bulkywaste.flow;

import static jp.kakuu.bulkywaste.flow.Flows.MAY_7;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import jp.kakuu.bulkywaste.application.SettlementService;
import jp.kakuu.bulkywaste.domain.calendar.BusinessCalendar;
import jp.kakuu.bulkywaste.domain.time.JapanTime;
import jp.kakuu.bulkywaste.support.WorkflowTest;
import jp.kakuu.bulkywaste.support.World;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** 画面と API の入口で、境目の値・失敗の返し方（4xx）・誰が何を見られるかを確かめる。 */
@WorkflowTest
@Import(Flows.class)
class WebBoundaryTest {

  @Autowired MockMvc mvc;
  @Autowired World world;
  @Autowired Flows flows;
  @Autowired BusinessCalendar calendar;
  @Autowired SettlementService settlements;

  static final RequestPostProcessor STAFF = user("staff01").roles("STAFF");
  static final RequestPostProcessor VENDOR_EAST = user("vendor-east").roles("VENDOR");

  @BeforeEach
  void reset() {
    world.reset();
  }

  private ResultActions apply(int townId, LocalDate date, Map<Integer, Integer> quantities)
      throws Exception {
    MockHttpServletRequestBuilder req =
        post("/apply")
            .with(csrf())
            .param("townId", String.valueOf(townId))
            .param("collectionDate", date.toString())
            .param("applicantName", "架空 花子")
            .param("addressLine", "1-2-3")
            .param("phone", "090-0000-0000")
            .param("email", "hanako@example.invalid")
            .param("placement", "玄関の前");
    quantities.forEach((k, v) -> req.param("quantities[" + k + "]", String.valueOf(v)));
    return mvc.perform(req);
  }

  private ResultActions apply(LocalDate date, Map<Integer, Integer> quantities) throws Exception {
    return apply(1, date, quantities);
  }

  private static final Map<Integer, Integer> ONE = Map.of(1, 1);

  private void setClock(java.time.ZonedDateTime at) {
    world.clock.set(at.toLocalDateTime().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
  }

  // ---- 申し込みの境目（依頼書 3.1、Q-9・Q-10） ----

  @Test
  void 申し込みの締め切りの1秒前は受け付け_締め切りちょうどは422() throws Exception {
    var deadline = calendar.applicationDeadline(MAY_7).at();
    setClock(deadline.minusSeconds(1));
    apply(MAY_7, ONE).andExpect(status().is3xxRedirection());
    setClock(deadline);
    apply(MAY_7, ONE)
        .andExpect(status().isUnprocessableContent())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("その収集日は選べません")));
  }

  @Test
  void 今日から60日目は選べ_61日目は選べない() throws Exception {
    LocalDate june22 = LocalDate.of(2027, 6, 22); // 東の火曜
    world.clock.set("2027-04-22T10:00:00"); // 61 日目
    apply(june22, ONE).andExpect(status().isUnprocessableContent());
    world.clock.set("2027-04-23T10:00:00"); // 60 日目
    apply(june22, ONE).andExpect(status().is3xxRedirection());
  }

  @Test
  void 受付は4月1日9時から_10月1日からは止める() throws Exception {
    LocalDate april13 = LocalDate.of(2027, 4, 13);
    world.clock.set("2027-04-01T08:59:59");
    apply(april13, ONE)
        .andExpect(status().isUnprocessableContent())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("受け付けていません")));
    world.clock.set("2027-04-01T09:00:00");
    apply(april13, ONE).andExpect(status().is3xxRedirection());
    world.clock.set("2027-10-01T00:00:00");
    apply(LocalDate.of(2027, 9, 30), ONE).andExpect(status().isUnprocessableContent());
  }

  @Test
  void 品目は10個まで_11個とテレビは422() throws Exception {
    apply(MAY_7, Map.of(1, 10)).andExpect(status().is3xxRedirection());
    apply(MAY_7, Map.of(1, 11)).andExpect(status().isUnprocessableContent());
    apply(MAY_7, Map.of(101, 1))
        .andExpect(status().isUnprocessableContent())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("受け付けない品目")));
    apply(MAY_7, Map.of()).andExpect(status().isUnprocessableContent());
    assertThat(world.slotCount(1, MAY_7)).isEqualTo(1);
  }

  @Test
  void 一日の枠は30件まで_31件目は409() throws Exception {
    for (int i = 0; i < 29; i++) {
      flows.apply(MAY_7, ONE);
    }
    apply(MAY_7, ONE).andExpect(status().is3xxRedirection());
    apply(MAY_7, ONE)
        .andExpect(status().isConflict())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("枠がいっぱい")));
    assertThat(world.slotCount(1, MAY_7)).isEqualTo(30);
  }

  @Test
  void 一日の品目は60個まで_61個目は409() throws Exception {
    for (int i = 0; i < 5; i++) {
      flows.apply(MAY_7, Map.of(1, 10));
    }
    flows.apply(MAY_7, Map.of(1, 9));
    apply(MAY_7, ONE).andExpect(status().is3xxRedirection());
    apply(MAY_7, ONE).andExpect(status().isConflict());
    assertThat(world.slotItems(1, MAY_7)).isEqualTo(60);
    assertThat(world.slotsMatchReservations()).isTrue();
  }

  // ---- 失敗の返し方（500 にしない） ----

  @Test
  void 入力の形の崩れは400_無いURLは404_決済会社に届かないと503() throws Exception {
    mvc.perform(get("/apply/dates").param("townId", "abc")).andExpect(status().isBadRequest());
    mvc.perform(get("/r/" + "A".repeat(43))).andExpect(status().isNotFound());
    mvc.perform(get("/staff/reservations/999999").with(STAFF)).andExpect(status().isNotFound());
    var c = flows.applyDefault();
    world.gateway.createUnavailable(true);
    var session = new org.springframework.mock.web.MockHttpSession();
    mvc.perform(get("/r/" + c.token()).session(session)).andExpect(status().isOk());
    mvc.perform(post("/r/" + c.token() + "/pay").with(csrf()).session(session))
        .andExpect(status().isServiceUnavailable());
    assertThat(world.status(c.reservationId())).isEqualTo("AWAITING_PAYMENT");
  }

  @Test
  void 通知は署名が違えば401_本文が崩れていれば400_知らない支払いは200() throws Exception {
    String body =
        World.event(
            World.newEventId(), "payment.succeeded", "pay_x", "ord_x", 100, world.occurredAtNow());
    mvc.perform(
            post("/api/payments/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Signature", world.sign(body + " "))
                .content(body))
        .andExpect(status().isUnauthorized());
    String broken = "{\"event_id\":";
    mvc.perform(
            post("/api/payments/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Signature", world.sign(broken))
                .content(broken))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value(400));
    mvc.perform(
            post("/api/payments/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Signature", world.sign(body))
                .content(body))
        .andExpect(status().isOk());
    assertThat(world.count("SELECT count(*) FROM reservation")).isZero();
  }

  // ---- 誰が何を見られるか ----

  @Test
  void ログインしていなければ職員と業者の画面はログインへ_役割が違えば403() throws Exception {
    mvc.perform(get("/staff/reservations")).andExpect(redirectedUrl("/login"));
    mvc.perform(get("/vendor/collections")).andExpect(redirectedUrl("/login"));
    mvc.perform(get("/staff/reservations").with(VENDOR_EAST)).andExpect(status().isForbidden());
    mvc.perform(get("/vendor/collections").with(STAFF)).andExpect(status().isForbidden());
    mvc.perform(get("/staff/settlements/2027-04-01.csv").with(VENDOR_EAST))
        .andExpect(status().isForbidden());
  }

  @Test
  void CSRFの印が無い送信は403_画面はリファラを送らない() throws Exception {
    mvc.perform(post("/apply").param("townId", "1")).andExpect(status().isForbidden());
    mvc.perform(get("/apply"))
        .andExpect(header().string("Referrer-Policy", "no-referrer"))
        .andExpect(header().exists("Content-Security-Policy"));
  }

  @Test
  void 初めのパスワードのままなら変えるまで職員の画面を使えない() throws Exception {
    world
        .jdbc
        .sql("UPDATE app_user SET must_change_password = true WHERE username = 'staff01'")
        .update();
    mvc.perform(get("/staff/reservations").with(STAFF))
        .andExpect(redirectedUrl("/account/password"));
    mvc.perform(get("/account/password").with(STAFF)).andExpect(status().isOk());
  }

  @Test
  void 業者は自分の地区の確定分だけを見て_メールと金額は見えず_ほかの地区の結果は404() throws Exception {
    long east = flows.confirmed();
    var west = flows.apply(5, LocalDate.of(2027, 5, 6), ONE);
    flows.paidAndNotified(flows.startPayment(west.reservationId()));
    flows.apply(MAY_7, ONE); // 支払い待ちは載せない
    world.clock.set("2027-05-06T09:00:00");
    String page =
        mvc.perform(get("/vendor/collections").with(VENDOR_EAST))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    assertThat(page).contains("たんす").doesNotContain("@example.invalid").doesNotContain("円");
    assertThat(page.split("data-reception=", -1)).hasSize(2);
    mvc.perform(
            post("/vendor/collections/" + west.reservationId() + "/result")
                .with(VENDOR_EAST)
                .with(csrf())
                .param("result", "COLLECTED"))
        .andExpect(status().isNotFound());
    assertThat(east).isPositive();
  }

  @Test
  void 業者の結果は収集日の当日だけ登録でき_次の日は422() throws Exception {
    long id = flows.confirmed();
    world.clock.set("2027-05-07T23:59:59");
    mvc.perform(
            post("/vendor/collections/" + id + "/result")
                .with(VENDOR_EAST)
                .with(csrf())
                .param("result", "COLLECTED"))
        .andExpect(status().is3xxRedirection());
    world.clock.set("2027-05-08T00:00:00");
    mvc.perform(
            post("/vendor/collections/" + id + "/result")
                .with(VENDOR_EAST)
                .with(csrf())
                .param("result", "NOT_PUT_OUT"))
        .andExpect(status().isUnprocessableContent());
    assertThat(
            world
                .jdbc
                .sql("SELECT collection_result FROM reservation WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .single())
        .isEqualTo("COLLECTED");
  }

  // ---- 職員の画面 ----

  @Test
  void 職員は名前で探せ_メール未送信と要確認の印が見える() throws Exception {
    world.mail.failing(true);
    var c = flows.applyDefault();
    world.mail.failing(false);
    flows.apply(MAY_7, ONE);
    String page =
        mvc.perform(get("/staff/reservations").with(STAFF).param("name", "架空"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    assertThat(page.split("mail-unsent\"", -1)).hasSize(2);
    world
        .jdbc
        .sql("UPDATE reservation SET needs_attention = true, attention_note = 'x' WHERE id = :id")
        .param("id", c.reservationId())
        .update();
    mvc.perform(get("/staff/reservations").with(STAFF))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("needs-attention\"")));
    mvc.perform(get("/staff/reservations").with(STAFF).param("name", "該当しない名前"))
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("mail-unsent\""))));
  }

  @Test
  void 職員が電話で受けた申し込みも同じ決まりで受け_満杯の日への変更は409で元の日のまま() throws Exception {
    mvc.perform(
            post("/staff/apply")
                .with(STAFF)
                .with(csrf())
                .param("townId", "1")
                .param("collectionDate", MAY_7.toString())
                .param("quantities[1]", "1")
                .param("applicantName", "電話 太郎")
                .param("addressLine", "1-2-3")
                .param("phone", "090-1111-2222")
                .param("email", "denwa@example.invalid")
                .param("placement", "門の前"))
        .andExpect(redirectedUrlPattern("/staff/reservations/*?created"));
    long id = world.count("SELECT max(id) FROM reservation");
    LocalDate may11 = LocalDate.of(2027, 5, 11);
    for (int i = 0; i < 30; i++) {
      flows.apply(may11, ONE);
    }
    mvc.perform(
            post("/staff/reservations/" + id + "/change-date")
                .with(STAFF)
                .with(csrf())
                .param("collectionDate", may11.toString()))
        .andExpect(status().isConflict());
    assertThat(world.slotCount(1, MAY_7)).isEqualTo(1);
    assertThat(world.slotCount(1, may11)).isEqualTo(30);
    assertThat(world.count("SELECT count(*) FROM audit_log WHERE actor_type = 'STAFF'"))
        .isPositive();
  }

  @Test
  void 集計のCSVは作った日だけ取れ_まだの日は404() throws Exception {
    world.clock.set("2027-04-02T01:00:00");
    settlements.catchUp();
    mvc.perform(get("/staff/settlements/2027-04-01.csv").with(STAFF))
        .andExpect(status().isOk())
        .andExpect(
            header()
                .string(
                    "Content-Disposition",
                    org.hamcrest.Matchers.containsString("settlement-2027-04-01.csv")))
        .andExpect(content().contentTypeCompatibleWith("text/csv"));
    mvc.perform(get("/staff/settlements/2027-04-02.csv").with(STAFF))
        .andExpect(status().isNotFound());
    mvc.perform(get("/staff/settlements/not-a-date.csv").with(STAFF))
        .andExpect(status().isBadRequest());
    assertThat(JapanTime.dateOf(world.now())).isEqualTo(LocalDate.of(2027, 4, 2));
  }
}
