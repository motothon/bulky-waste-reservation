package jp.kakuu.bulkywaste.e2e;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import com.deque.html.axecore.playwright.AxeBuilder;
import com.microsoft.playwright.APIRequestContext;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.RequestOptions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * compose で起動した一式を、本物のブラウザで住民・職員・業者として通しで操作する。
 *
 * <p>scripts/e2e.sh が 2 段に分けて動かす。1 段目はアプリの時計を 2027-04-20 にして住民の申し込み〜支払い〜確定と職員の検索、 2
 * 段目はアプリの時計を収集日（2027-05-07）にして業者の結果登録。1 段目で作った申し込みは target/e2e-state.properties で 2
 * 段目に渡す。各画面でアクセシビリティ（axe-core、WCAG 2.1 AA）の重大・深刻な違反が無いことも確かめる。
 */
class BrowserJourneyTest {

  static final String APP = env("E2E_APP_URL", "http://localhost:18080");
  static final String STUB = env("E2E_STUB_URL", "http://localhost:18090");
  static final String MAIL = env("E2E_MAIL_URL", "http://localhost:18025");
  static final Path STATE = Path.of("target", "e2e-state.properties");

  static Playwright playwright;
  static Browser browser;
  BrowserContext context;
  Page page;

  @BeforeAll
  static void launch() {
    playwright = Playwright.create();
    browser = playwright.chromium().launch();
  }

  @AfterAll
  static void close() {
    playwright.close();
  }

  @BeforeEach
  void open() {
    context = browser.newContext(new Browser.NewContextOptions().setLocale("ja-JP"));
    page = context.newPage();
    page.setDefaultTimeout(15_000);
  }

  @AfterEach
  void closeContext() {
    context.close();
  }

  @Test
  @Tag("phase1")
  void 住民が申し込み_カードで払い_通知で確定し_職員が電話の問い合わせで探せる() throws Exception {
    String email = "e2e-" + UUID.randomUUID().toString().substring(0, 8) + "@example.invalid";

    // 住民：申し込み
    page.navigate(APP + "/apply");
    accessible("申し込み");
    page.selectOption("#townId", "1");
    page.locator("#date-2027-05-07").check();
    // 住民がキーで打つのと同じ形で入れる（合計は打ったとき・欄を離れたときに出し直す）
    page.locator("#qty-10").pressSequentially("2");
    page.locator("#qty-16").pressSequentially("1");
    assertThat(page.locator("#total")).containsText("2,800");
    page.fill("#applicantName", "通し 花子");
    page.fill("#addressLine", "1-2-3");
    page.fill("#phone", "090-1234-5678");
    page.fill("#email", email);
    page.fill("#placement", "玄関の前");
    page.locator("#apply-form button[type=submit]").click();
    page.waitForURL(Pattern.compile(".*/r/[A-Za-z0-9_-]{43}$"));
    assertThat(page.locator("#status")).hasText("支払い待ち");
    String receptionNumber = page.locator("#reception-number").textContent().strip();
    accessible("確認（支払い待ち）");

    // 受付のメールに確認画面の URL がある
    String mailUrl = waitForMailUrl(email);
    assertThat(mailUrl).startsWith(APP + "/r/");

    // 住民：支払い（決済会社の画面へ移る。決済会社の役は代役の操作用 API で「払われた」にする）
    page.locator("#pay").click();
    page.waitForURL(Pattern.compile(Pattern.quote(STUB) + "/pay/.+"));
    String paymentId = page.url().substring(page.url().lastIndexOf('/') + 1);
    var completed =
        api()
            .post(
                STUB + "/_stub/payments/" + paymentId + "/complete",
                RequestOptions.create()
                    .setHeader("Content-Type", "application/json")
                    .setData("{\"outcome\":\"succeeded\"}"));
    assertThat(completed.ok()).isTrue();

    // 住民：メールの URL から確認画面を開き直すと確定している（通知は別に届くので、少し待つ）
    page.navigate(mailUrl);
    for (int i = 0; i < 20 && !page.locator("#status").textContent().contains("確定"); i++) {
      page.waitForTimeout(500);
      page.reload();
    }
    assertThat(page.locator("#status")).hasText("確定");
    assertThat(page.locator("#total-yen")).hasText("2,800円");
    accessible("確認（確定）");

    // 職員：電話の問い合わせで名前から探す（初回はパスワードを変えるまで使えない）
    page.navigate(APP + "/staff/reservations");
    page.waitForURL("**/login");
    accessible("ログイン");
    login("staff01", required("E2E_STAFF_PASSWORD"));
    page.waitForURL("**/account/password");
    accessible("パスワードの変更");
    changePassword(required("E2E_STAFF_PASSWORD"));
    page.waitForURL("**/staff/reservations");
    page.fill("#name", "通し");
    button("探す").click();
    var row =
        page.locator("#reservations tr", new Page.LocatorOptions().setHasText(receptionNumber));
    assertThat(row).containsText("確定");
    accessible("職員の一覧");
    row.locator("a").first().click();
    assertThat(page.locator("main")).containsText(receptionNumber);
    accessible("職員の詳細");

    var state = new Properties();
    state.setProperty("receptionNumber", receptionNumber);
    state.setProperty("residentUrl", mailUrl);
    Files.createDirectories(STATE.getParent());
    try (var out = Files.newBufferedWriter(STATE)) {
      state.store(out, "1 段目で作った申し込み（2 段目の業者の確認で使う）");
    }
  }

  @Test
  @Tag("phase2")
  void 収集日に業者が自分の地区の収集リストで結果を登録し_住民の画面に出る() throws Exception {
    var state = new Properties();
    try (var in = Files.newBufferedReader(STATE)) {
      state.load(in);
    }
    String receptionNumber = state.getProperty("receptionNumber");

    page.navigate(APP + "/vendor/collections");
    page.waitForURL("**/login");
    login("vendor-east", required("E2E_VENDOR_PASSWORD"));
    page.waitForURL("**/account/password");
    changePassword(required("E2E_VENDOR_PASSWORD"));
    page.waitForURL("**/vendor/collections");
    var row = page.locator("tr[data-reception='" + receptionNumber + "']");
    assertThat(row).containsText("たんす");
    assertThat(page.locator("#collections")).not().containsText("@example.invalid");
    accessible("収集リスト");
    row.locator("button", new com.microsoft.playwright.Locator.LocatorOptions().setHasText("収集した"))
        .click();
    assertThat(page.locator("[role=status]")).containsText("登録しました");
    assertThat(page.locator("tr[data-reception='" + receptionNumber + "'] .result"))
        .hasText("収集した");

    page.navigate(state.getProperty("residentUrl"));
    assertThat(page.locator("#collection-result")).hasText("収集しました");
  }

  // ---- 部品 ----

  private com.microsoft.playwright.Locator button(String name) {
    return page.getByRole(
        AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name).setExact(true));
  }

  private void login(String username, String password) {
    page.fill("#username", username);
    page.fill("#password", password);
    button("ログイン").click();
  }

  private void changePassword(String current) {
    String next = "e2e-" + UUID.randomUUID();
    page.fill("#current", current);
    page.fill("#next", next);
    page.fill("#confirm", next);
    button("変える").click();
  }

  /** WCAG 2.1 A・AA の、影響が「重大」「深刻」の違反が無いこと。 */
  private void accessible(String screen) {
    var results =
        new AxeBuilder(page)
            .withTags(List.of("wcag2a", "wcag2aa", "wcag21a", "wcag21aa"))
            .analyze();
    var severe =
        results.getViolations().stream()
            .filter(v -> "serious".equals(v.getImpact()) || "critical".equals(v.getImpact()))
            .map(v ->
                v.getId()
                    + "（"
                    + v.getHelp()
                    + "）"
                    + v.getNodes().stream().map(n -> n.getHtml()).toList())
            .toList();
    assertThat(severe).as(screen + " のアクセシビリティ").isEmpty();
  }

  private APIRequestContext api() {
    return playwright.request().newContext();
  }

  private static final Pattern MESSAGE_ID = Pattern.compile("\"ID\":\"([^\"]+)\"");

  /** Mailpit に届いた受付のメールから、確認画面の URL を取り出す。 */
  private String waitForMailUrl(String email) throws InterruptedException {
    var http = api();
    Pattern url = Pattern.compile(Pattern.quote(APP) + "/r/[A-Za-z0-9_-]{43}");
    for (int i = 0; i < 30; i++) {
      var found =
          http.get(
              MAIL + "/api/v1/search",
              RequestOptions.create().setQueryParam("query", "to:" + email));
      Matcher id = MESSAGE_ID.matcher(found.text());
      if (id.find()) {
        var message = http.get(MAIL + "/api/v1/message/" + id.group(1)).text();
        Matcher m = url.matcher(message);
        if (m.find()) {
          return m.group();
        }
      }
      Thread.sleep(500);
    }
    throw new AssertionError("受付のメールが届きません: " + email);
  }

  private static String env(String name, String fallback) {
    String v = System.getenv(name);
    return v == null || v.isBlank() ? fallback : v;
  }

  private static String required(String name) {
    String v = System.getenv(name);
    if (v == null || v.isBlank()) {
      throw new IllegalStateException(name + " を環境変数で渡してください（scripts/e2e.sh が .env から渡します）");
    }
    return v;
  }
}
