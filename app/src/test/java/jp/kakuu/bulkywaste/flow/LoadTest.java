package jp.kakuu.bulkywaste.flow;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import jp.kakuu.bulkywaste.support.TestcontainersConfiguration;
import jp.kakuu.bulkywaste.support.WorkflowTestConfiguration;
import jp.kakuu.bulkywaste.support.World;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * 20 人が同時に使っても画面が待たされないこと（依頼書 6 の性能の目安：20 人同時で 1 秒以内）。本物の HTTP で、 申し込みの画面・収集日の一覧・申し込み・確認画面を 20
 * 人が並行して繰り返し、応答時間の 95% 点を見る。
 *
 * <p>結果は target/perf-summary.md に書き、CI の Job Summary に載せる。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, WorkflowTestConfiguration.class})
class LoadTest {

  static final int USERS = 20;
  static final int ROUNDS = 5;
  static final Duration P95_LIMIT = Duration.ofSeconds(1);
  static final Pattern CSRF = Pattern.compile("name=\"_csrf\"\\s+value=\"([^\"]+)\"");

  @LocalServerPort int port;
  @Autowired World world;

  record Sample(String step, long millis, int status) {}

  @Test
  void 二十人が同時に申し込んでも_応答の95パーセントが1秒以内で_失敗が無い() throws Exception {
    world.reset();
    // 東の火・金（4/20 時点で申し込める日）に散らす。1 日 30 件の枠を超えない
    List<LocalDate> dates =
        List.of(
            LocalDate.of(2027, 5, 7),
            LocalDate.of(2027, 5, 11),
            LocalDate.of(2027, 5, 14),
            LocalDate.of(2027, 5, 18),
            LocalDate.of(2027, 5, 21));
    // 測る前に一度通して、画面の組み立て・JIT の初回分を外す（その申し込みは数えない）
    journey(newClient(), new ArrayList<>(), 99, LocalDate.of(2027, 5, 25));
    world.reset();

    var samples = Collections.synchronizedList(new ArrayList<Sample>());
    var tokens = new ConcurrentHashMap<Integer, String>();
    var start = new CountDownLatch(1);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var futures = new ArrayList<java.util.concurrent.Future<?>>();
      for (int u = 0; u < USERS; u++) {
        int user = u;
        futures.add(
            pool.submit(() -> {
              start.await();
              var http = newClient();
              for (int r = 0; r < ROUNDS; r++) {
                var date = dates.get((user + r) % dates.size());
                tokens.put(user * ROUNDS + r, journey(http, samples, user, date));
              }
              return null;
            }));
      }
      start.countDown();
      for (var f : futures) {
        f.get();
      }
    }

    var failures = samples.stream().filter(s -> s.status() >= 400).toList();
    Files.createDirectories(Path.of("target"));
    Files.writeString(
        Path.of("target", "perf-summary.md"), summarize(samples), StandardCharsets.UTF_8);
    assertThat(failures).isEmpty();
    assertThat(tokens).hasSize(USERS * ROUNDS);
    assertThat(world.slotsMatchReservations()).isTrue();
    // 本物の HTTP で送ったフォームの日本語が、そのまま（UTF-8 で）入っている
    assertThat(world.count("SELECT count(*) FROM reservation WHERE applicant_name LIKE '負荷 %'"))
        .isEqualTo(USERS * ROUNDS);
    assertThat(percentile(samples.stream().map(Sample::millis).toList(), 95))
        .isLessThanOrEqualTo(P95_LIMIT.toMillis());
  }

  private static HttpClient newClient() {
    return HttpClient.newBuilder()
        .cookieHandler(new CookieManager())
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(5))
        .build();
  }

  /** 1 人の住民の一回分：申し込みの画面 → 収集日の一覧 → 申し込む → 確認画面。確認画面の URL を返す。 */
  private String journey(HttpClient http, List<Sample> samples, int user, LocalDate date)
      throws Exception {
    var form = call(http, samples, "GET /apply", get("/apply"));
    var m = CSRF.matcher(form.body());
    assertThat(m.find()).isTrue();
    String town = String.valueOf(1 + user % 4);
    call(http, samples, "GET /apply/dates", get("/apply/dates?townId=" + town));
    var applied =
        call(
            http,
            samples,
            "POST /apply",
            post(
                "/apply",
                Map.of(
                    "_csrf",
                    m.group(1),
                    "townId",
                    town,
                    "collectionDate",
                    date.toString(),
                    "quantities[1]",
                    "1",
                    "applicantName",
                    "負荷 " + user,
                    "addressLine",
                    "1-2-3",
                    "phone",
                    "090-0000-0000",
                    "email",
                    "load" + user + "@example.invalid",
                    "placement",
                    "玄関の前")));
    String location = applied.headers().firstValue("Location").orElseThrow();
    call(http, samples, "GET /r/{token}", get(URI.create(location).getPath()));
    return location;
  }

  private HttpRequest get(String path) {
    return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
  }

  private HttpRequest post(String path, Map<String, String> form) {
    String body =
        form.entrySet().stream()
            .map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
            .collect(Collectors.joining("&"));
    return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
        .header("Content-Type", "application/x-www-form-urlencoded")
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build();
  }

  private static String enc(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8);
  }

  private static HttpResponse<String> call(
      HttpClient http, List<Sample> samples, String step, HttpRequest req) throws Exception {
    long t0 = System.nanoTime();
    var res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    samples.add(new Sample(step, (System.nanoTime() - t0) / 1_000_000, res.statusCode()));
    return res;
  }

  static long percentile(List<Long> values, int p) {
    var sorted = values.stream().sorted().toList();
    int idx = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
    return sorted.get(Math.max(0, idx));
  }

  private static String summarize(List<Sample> samples) {
    var sb = new StringBuilder();
    sb.append("## 性能の確かめ（20 人同時・各 ").append(ROUNDS).append(" 回）\n\n");
    sb.append(
        "| 操作 | 回数 | p50 (ms) | p95 (ms) | 最大 (ms) | 4xx/5xx |\n|---|---:|---:|---:|---:|---:|\n");
    var bySteps =
        samples.stream()
            .collect(
                Collectors.groupingBy(Sample::step, java.util.TreeMap::new, Collectors.toList()));
    bySteps.forEach((step, list) -> {
      var ms = list.stream().map(Sample::millis).toList();
      sb.append("| ")
          .append(step)
          .append(" | ")
          .append(list.size())
          .append(" | ")
          .append(percentile(ms, 50))
          .append(" | ")
          .append(percentile(ms, 95))
          .append(" | ")
          .append(ms.stream().mapToLong(Long::longValue).max().orElse(0))
          .append(" | ")
          .append(list.stream().filter(s -> s.status() >= 400).count())
          .append(" |\n");
    });
    var all = samples.stream().map(Sample::millis).toList();
    sb.append("\n全体の p95: **")
        .append(percentile(all, 95))
        .append(" ms**（目安 ")
        .append(P95_LIMIT.toMillis())
        .append(" ms 以内）\n");
    return sb.toString();
  }
}
