# bulky-waste-reservation

架空市の「粗大ごみの収集予約と手数料の支払い」システム（試行: 2027-04-01〜2027-09-30）。
PR #1 で土台（ビルド・DB・決済とメールの代役・日時の差し替え・CI）、PR #2 で画面と業務の処理を載せた。

## 必要なもの

- Git と Git Bash（Windows の場合。以下のコマンドはすべて Git Bash で打つ）
- Eclipse Temurin 25（JDK）。`JAVA_HOME` を JDK 25 に向ける
  - 例（Windows・Git Bash）: `export JAVA_HOME="/c/Program Files/Eclipse Adoptium/jdk-25.0.5.10002-hotspot"`
- Docker（Docker Desktop など。`docker compose` が使えること）
- `openssl`・`curl`（Git Bash に入っている）

Maven・Gradle を別に入れる必要はない（Maven Wrapper `./mvnw` を使う）。

## 起動の手順（上から順に）

```bash
# 1. 取得
git clone https://github.com/motothon/bulky-waste-reservation.git
cd bulky-waste-reservation

# 2. ビルドと試験（書き方の検査・単体・DB の制約・決済とメールの代役の契約試験）
#    Testcontainers が Docker で PostgreSQL と Mailpit を起動するので、Docker を先に起動しておく
./mvnw verify

# 3. 秘密の値を乱数で入れた .env を作る（.env はコミットしない。見本は env.sample）
scripts/init-env.sh

# 4. 全サービスを起動し、ヘルスチェックが全部正常になるまで待つ
docker compose up -d --build --wait

# 5. 外から確かめる（ヘルスチェック・ポート・マイグレーション・アプリの時計・通知の署名）
scripts/smoke.sh

# 6. ブラウザで通して確かめる（Playwright・axe-core。初回はブラウザを自動で取ってくる）
#    住民の申し込み → 支払い → 確定、職員の検索（時計 2027-04-20）、業者の結果登録（時計を収集日 2027-05-07 にして起動し直す）
#    初回パスワードから始めるため、compose の DB を消して作り直す
scripts/e2e.sh
```

止めるとき: `docker compose down`（DB の中身も消すときは `docker compose down -v`）。

## 使うポート

すべて `127.0.0.1` だけに開ける（ほかの端末からは見えない）。5173・8787 は使わない。

| サービス | ホスト側 | 中身 |
|---|---|---|
| app | 18080 | アプリ本体。`/actuator/health`・`/actuator/info` |
| payment-stub | 18090 | 決済代行の代わり（別紙4） |
| mailpit | 11025 / 18025 | メールの代わり。SMTP / 受信箱の画面と API（<http://localhost:18025>） |
| db | 15433 | PostgreSQL 19（DB 名・利用者名 `bulkywaste`、パスワードは `.env` の `DB_PASSWORD`） |

## 画面（ブラウザで開く）

| 画面 | URL | 使う人 |
|---|---|---|
| 申し込み | <http://localhost:18080/apply> | 住民（ログインなし） |
| 申し込みの確認 | 申し込んだ直後に移る `/r/…` の URL。メール（Mailpit <http://localhost:18025>）にも届く | 住民 |
| ログイン | <http://localhost:18080/login> | 職員・業者。初回は自分のパスワードへの変更を求められる |
| 申し込みの一覧・詳細・電話の申し込み・夜の集計 | `/staff/reservations`・`/staff/reservations/{id}`・`/staff/apply`・`/staff/settlements` | 職員 |
| 収集リスト | `/vendor/collections` | 業者（自社の地区の今日から 7 日先まで） |

試行期間（2027-04-01 9:00〜）より前は申し込めないので、手で試すときは日時を指定して起動する（次の節）。

### 手で通して確かめる手順

```bash
APP_CLOCK_START=2027-04-20T10:00:00+09:00 docker compose up -d --wait app
```

1. <http://localhost:18080/apply> で町名（例 朝日町）を選ぶ → 収集日が出る → 日を選び、品目の個数を入れる（合計が出る）→ 氏名などを入れて「申し込む」。
2. 確認の画面（状態「支払い待ち」）で「カードで支払う」→ 決済の代わりの画面で「支払う（成功）」→ 確認の画面に戻り「確定」。Mailpit に受付と確定のメールが届く。
3. <http://localhost:18080/login> に `staff01` と `.env` の `INITIAL_STAFF_PASSWORD` で入る → パスワードを変える → 一覧で受付番号を探す → 詳細で取り消し・品目を減らす・収集日を変える・返金（金額と理由）ができる。
4. 業者の結果の登録は収集日の当日だけできる。例 `APP_CLOCK_START=2027-04-23T10:00:00+09:00 docker compose up -d --wait app` で起動し直し、`vendor-east`（`INITIAL_VENDOR_PASSWORD`）で「収集した」「出ていなかった」を押す。

### 決まりごと（PR #2 で決めたこと）

- 枠は地区と収集日ごとに 30 件・60 個まで。支払い待ちの間は 30 分だけ枠を取っておき、過ぎたら見回り（30 秒ごと）が空ける。空けた後に入金が届いたら、枠が残っていれば確定、無ければ全額を自動で返金し、職員の画面に「要確認」を出す。
- 申し込みの締め切り（収集日の 3 開庁日前の 17:00）までに未払いなら取り消す。締め切り後の入金・古い支払い画面からの入金は全額を自動で返金する。
- 返金の返事が無いときは、同じ `request_id` で送り直す（二重には返金されない）。返金が済んだと分かってからメールを送り、その日の集計に入れる。
- メールが送れなかった申し込みは、職員の一覧と詳細に「メール未送信」と出る（詳細から送り直せる。確認画面の URL の入ったメールは URL を作り直す）。
- 夜の集計は 1:00 を過ぎると前の日の分を作る。動かなかった日は次に動いたときに作る。CSV は `/staff/settlements` から受け取る（UTF-8 BOM 付き・CRLF）。

## 今の日時を指定して起動する

アプリは「今」を `java.time.Clock` の 1 か所（`ClockConfig`）からだけ取る。`.env` か環境変数で指定する。

| 変数 | 意味 |
|---|---|
| `APP_CLOCK_START` | 起動したときの「今」。例 `2027-04-28T16:59:00+09:00`。空なら本物の時計 |
| `APP_CLOCK_MODE` | `TICKING`（指定日時から進む・既定）か `FIXED`（指定日時で止まる） |

```bash
APP_CLOCK_START=2027-04-28T16:59:00+09:00 APP_CLOCK_MODE=FIXED docker compose up -d --wait app
curl -s http://localhost:18080/actuator/info
# → {"clock":{"mode":"FIXED","now":"2027-04-28T16:59+09:00[Asia/Tokyo]","overridden":true}}
docker compose up -d --wait app   # 指定を外して本物の時計に戻す
```

業務の日付境界（締め切り・60 日先・夜の集計の 1 日）は、JVM や DB の既定のタイムゾーンに関係なく日本時間で決める。
DB の日時は `timestamptz`、収集日などの暦の日は `date`。試験の JVM はわざと `Pacific/Honolulu` で動かしている。

## 初期アカウント

職員 `staff01`〜`staff03`、業者 `vendor-east`（架空清掃・東）・`vendor-west`（架空環境サービス・西）。
初回パスワードは `.env` の `INITIAL_STAFF_PASSWORD`（職員）と `INITIAL_VENDOR_PASSWORD`（業者）。
初回の起動でハッシュにして DB に入れ、以後は `.env` を変えても上書きしない（`must_change_password` は true）。

## 決済代行の代わり（payment-stub）

別紙4の API（`POST /payments`・`GET /payments/{payment_id}`・`POST /refunds`）に加え、試験から動きを選ぶ管理 API がある。

| 起こしたいこと | 送るもの |
|---|---|
| 支払いの成功 / 失敗 | `POST /_stub/payments/{payment_id}/complete` `{"outcome":"succeeded"}` / `{"outcome":"failed"}` |
| 通知が 2 回届く | 上に `"deliveries":2` を足す（2xx を返しても同じ通知をもう一度送る） |
| 通知が遅れて届く | 上に `"delay_ms":7200000` などを足す |
| 返金の返事が返らない（返金は済む / 済まない） | `POST /_stub/refund-behavior` `{"mode":"no_response_applied"}` / `{"mode":"no_response_not_applied"}`（`"count"` で次の何件に効くか） |
| 元に戻す | `POST /_stub/refund-behavior` `{"mode":"normal"}` |

- 通知の宛先は `PAYMENT_WEBHOOK_URL`（compose では `http://app:8080/api/payments/webhook`）。実行中に `PUT /_stub/config` `{"webhook_url":"..."}` で変えられる。
- 2xx 以外が返ると、同じ本文・同じ event_id で間隔を倍にしながら送り直す（既定 2 秒から、最大 8 回）。
- 送った通知は `GET /_stub/deliveries`（本文そのものは `GET /_stub/deliveries/{seq}/body`）で見られる。
- 同じ `request_id` の返金は二重に行わず、最初の結果を返す。支払額を超える返金は 422。
- 支払いの画面 `pay_url`（`http://localhost:18090/pay/{payment_id}`）で、手で成功・失敗を選ぶこともできる。

### 通知の署名を独立に確かめる手順

アプリやスタブのコードを使わず、本文と鍵から `openssl` で HMAC-SHA256 を計算して `X-Signature` と比べる。`scripts/smoke.sh` の 4 番目がこの手順そのもの。

```bash
STUB=http://localhost:18090
SECRET=$(sed -n 's/^PAYMENT_WEBHOOK_SECRET=//p' .env)
PID=$(curl -s -X POST $STUB/payments -H 'Content-Type: application/json' \
  -d '{"order_id":"manual-1","amount":2400,"return_url":"http://localhost:18080/"}' | sed -n 's/.*"payment_id":"\([^"]*\)".*/\1/p')
curl -s -X POST $STUB/_stub/payments/$PID/complete -H 'Content-Type: application/json' -d '{"outcome":"succeeded"}'
sleep 1
curl -s $STUB/_stub/deliveries          # 対象の "seq" と "signature"（スタブが付けた X-Signature）を見る
curl -s $STUB/_stub/deliveries/1/body -o body.json   # 1 は上で見た seq
openssl dgst -sha256 -hmac "$SECRET" -r body.json | cut -d' ' -f1   # signature と同じ値になる
```

## メールの代わり（Mailpit）

- 受信箱の API: `GET http://localhost:18025/api/v1/messages`・`GET /api/v1/message/{ID}`
- 送信失敗を起こす: `PUT http://localhost:18025/api/v1/chaos` `{"Recipient":{"ErrorCode":451,"Probability":100}}`（`{}` で元に戻す）

## CI（GitHub Actions）

| ワークフロー | 中身 |
|---|---|
| `CI` | `./mvnw verify`（Spotless・ArchUnit・JUnit・jqwik・Testcontainers・JaCoCo・20 人同時の性能）、compose 起動と `scripts/smoke.sh`、`scripts/e2e.sh`（ブラウザ）、gitleaks、Trivy |
| `CodeQL` | Java と Actions の危ない書き方の検査 |
| `Mutation` | PIT。毎晩、domain / application を変えた PR、ラベル `run-mutation` の PR で回す |
| Dependabot | Maven・Docker・compose・Actions の更新（5 日待つ） |

テスト結果・カバレッジ・ミューテーションは Job Summary（Markdown）と、単一の HTML（`test-latest.html`・`jacoco-latest.html`・`pit-latest.html`・`e2e-latest.html`）と性能の表（`perf-summary.md`。20 人同時で応答の 95% 点が 1 秒以内か）で出す。
