package jp.kakuu.bulkywaste.flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jp.kakuu.bulkywaste.support.WorkflowTest;
import jp.kakuu.bulkywaste.support.World;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** 住民が申し込み、カードで払い、通知で確定するまで（依頼書 3.1・3.2・5.1、別紙4）。 */
@WorkflowTest
class ResidentFlowTest {

  @Autowired MockMvc mvc;
  @Autowired World world;

  @BeforeEach
  void reset() {
    world.reset();
  }

  @Test
  void 申し込み_支払い_通知で確定し_同じ通知が2回届いても確定とメールは1回() throws Exception {
    world.clock.set("2027-04-20T10:00:00");
    var applied =
        mvc.perform(
                post("/apply")
                    .with(csrf())
                    .param("townId", "1")
                    .param("collectionDate", "2027-05-07")
                    .param("quantities[16]", "1")
                    .param("quantities[10]", "2")
                    .param("applicantName", "架空 花子")
                    .param("addressLine", "1-2-3")
                    .param("phone", "090-0000-0000")
                    .param("email", "hanako@example.invalid")
                    .param("placement", "玄関の前"))
            .andExpect(status().is3xxRedirection())
            .andReturn();
    String location = applied.getResponse().getRedirectedUrl();
    assertThat(location).matches("/r/[A-Za-z0-9_-]{43}");
    assertThat(world.slotCount(1, java.time.LocalDate.of(2027, 5, 7))).isEqualTo(1);
    assertThat(world.slotItems(1, java.time.LocalDate.of(2027, 5, 7))).isEqualTo(3);
    assertThat(world.mail.sent())
        .singleElement()
        .satisfies(m -> assertThat(m.getText()).contains("http://localhost:18080" + location));

    var pay =
        mvc.perform(post(location + "/pay").with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andReturn();
    var payment = world.gateway.payments().getFirst();
    assertThat(pay.getResponse().getRedirectedUrl())
        .isEqualTo("http://payment.test/pay/" + payment.paymentId());
    assertThat(payment.amount()).isEqualTo(1200 + 800 * 2);
    assertThat(payment.returnUrl()).doesNotContain(location.substring(3));

    world.gateway.complete(
        payment.paymentId(),
        jp.kakuu.bulkywaste.application.PaymentGateway.ProviderStatus.SUCCEEDED);
    String body =
        World.event(
            World.newEventId(),
            "payment.succeeded",
            payment.paymentId(),
            payment.orderId(),
            2800,
            world.occurredAtNow());
    for (int i = 0; i < 2; i++) {
      mvc.perform(
              post("/api/payments/webhook")
                  .contentType(MediaType.APPLICATION_JSON)
                  .header("X-Signature", world.sign(body))
                  .content(body))
          .andExpect(status().isOk());
    }

    assertThat(world.status(1)).isEqualTo("CONFIRMED");
    assertThat(world.mail.sent()).filteredOn(m -> m.getSubject().contains("確定")).hasSize(1);
    var page =
        mvc.perform(get(location))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(page).contains("確定").contains("2,800円");
  }
}
