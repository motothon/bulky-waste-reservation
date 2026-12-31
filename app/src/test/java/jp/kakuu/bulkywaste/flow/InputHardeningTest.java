package jp.kakuu.bulkywaste.flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jp.kakuu.bulkywaste.support.WorkflowTest;
import jp.kakuu.bulkywaste.support.World;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** 入口に来る変わった入力でも 500 にせず 4xx を返し、初回パスワードの職員を通さない（敵対レビューで見つけたもの）。 */
@WorkflowTest
@Import(Flows.class)
class InputHardeningTest {

  @Autowired MockMvc mvc;
  @Autowired World world;
  @Autowired Flows flows;

  static final RequestPostProcessor STAFF = user("staff01").roles("STAFF");

  @BeforeEach
  void reset() {
    world.reset();
  }

  @Test
  void 文字コード0の文字が入った入力は400で_DBに届かない() throws Exception {
    mvc.perform(
            post("/apply")
                .with(csrf())
                .param("townId", "1")
                .param("collectionDate", "2027-05-07")
                .param("quantities[1]", "1")
                .param("applicantName", "架空\u0000花子")
                .param("addressLine", "1-2-3")
                .param("phone", "090-0000-0000")
                .param("email", "hanako@example.invalid")
                .param("placement", "玄関の前"))
        .andExpect(status().isBadRequest());
    mvc.perform(get("/payment-return").param("order", "x\u0000"))
        .andExpect(status().isBadRequest());
    long id = flows.confirmed();
    mvc.perform(
            post("/staff/reservations/" + id + "/refund")
                .with(STAFF)
                .with(csrf())
                .param("amountYen", "100")
                .param("reason", "a\u0000b"))
        .andExpect(status().isBadRequest());
    String body =
        World.event("ev\u0000x", "payment.succeeded", "pay_x", "ord_x", 100, world.occurredAtNow());
    mvc.perform(
            post("/api/payments/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Signature", world.sign(body))
                .content(body))
        .andExpect(status().isBadRequest());
    assertThat(world.count("SELECT count(*) FROM reservation")).isEqualTo(1);
    assertThat(world.count("SELECT count(*) FROM refund")).isZero();
  }

  @Test
  void bcryptで扱えない長さの新しいパスワードは422() throws Exception {
    world
        .jdbc
        .sql("UPDATE app_user SET must_change_password = true WHERE username = 'staff01'")
        .update();
    String tooLong = "あ".repeat(25); // 75 バイト
    mvc.perform(
            post("/account/password")
                .with(STAFF)
                .with(csrf())
                .param("current", "test-only-staff-pass")
                .param("next", tooLong)
                .param("confirm", tooLong))
        .andExpect(status().isUnprocessableContent());
  }

  @Test
  void 初回パスワードのままの職員は電話の申し込みも入れられない() throws Exception {
    world
        .jdbc
        .sql("UPDATE app_user SET must_change_password = true WHERE username = 'staff01'")
        .update();
    mvc.perform(
            post("/apply")
                .with(STAFF)
                .with(csrf())
                .param("townId", "1")
                .param("collectionDate", "2027-05-07")
                .param("quantities[1]", "1")
                .param("applicantName", "電話 太郎")
                .param("addressLine", "1-2-3")
                .param("phone", "090-0000-0000")
                .param("email", "denwa@example.invalid")
                .param("placement", "門の前"))
        .andExpect(redirectedUrl("/account/password"));
    assertThat(world.count("SELECT count(*) FROM reservation")).isZero();
  }
}
