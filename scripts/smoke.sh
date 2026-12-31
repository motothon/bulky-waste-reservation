#!/usr/bin/env bash
# compose で起動した一式を外から確かめる（README の手順 4）。
#  1. 全サービスのヘルスチェックが healthy で、5173・8787 を使っていない
#  2. マイグレーションが全部成功している
#  3. アプリの /actuator/health が UP、/actuator/info に「今」の日時が出る
#  4. 決済代行スタブの通知の X-Signature を、アプリやスタブのコードを使わず openssl で再計算して一致する
# 使い方: scripts/smoke.sh   （.env の PAYMENT_WEBHOOK_SECRET を使う。値は表示しない）
set -euo pipefail
cd "$(dirname "$0")/.."

APP=http://localhost:18080
STUB=http://localhost:18090
fail() { echo "NG: $*" >&2; exit 1; }
ok() { echo "OK: $*"; }

# 1. ヘルスチェックとポート
services=(db mailpit payment-stub app)
for s in "${services[@]}"; do
  health=$(docker inspect --format '{{.State.Health.Status}}' "$(docker compose ps -q "$s")")
  [ "$health" = "healthy" ] || fail "$s のヘルスチェックが $health"
done
ok "全サービス healthy: ${services[*]}"
ports=$(docker compose ps --format '{{.Ports}}')
echo "$ports" | grep -Eq '(:|^)(5173|8787)->' && fail "5173 か 8787 を使っています: $ports"
ok "使用ポート（5173・8787 を含まない）: $(echo "$ports" | grep -oE '127\.0\.0\.1:[0-9]+' | sort -u | tr '\n' ' ')"

# 2. マイグレーション
result=$(docker compose exec -T db psql -U bulkywaste -d bulkywaste -tAc \
  "SELECT count(*) || ' 件, 全部成功=' || bool_and(success) FROM flyway_schema_history WHERE version IS NOT NULL")
echo "$result" | grep -q '全部成功=t' || fail "マイグレーション: $result"
ok "マイグレーション $result"

# 3. アプリのヘルスチェックと「今」
curl -fsS "$APP/actuator/health" | grep -q '"status":"UP"' || fail "アプリの health が UP でない"
ok "アプリ /actuator/health UP"
ok "アプリの時計 $(curl -fsS "$APP/actuator/info")"

# 4. 署名の独立検証
secret=${PAYMENT_WEBHOOK_SECRET:-$(sed -n 's/^PAYMENT_WEBHOOK_SECRET=//p' .env)}
[ -n "$secret" ] || fail "PAYMENT_WEBHOOK_SECRET が見つかりません"
order="smoke-$(date +%s)"
created=$(curl -fsS -X POST "$STUB/payments" -H 'Content-Type: application/json' \
  -d "{\"order_id\":\"$order\",\"amount\":2400,\"return_url\":\"http://localhost:18080/done\"}")
payment_id=$(echo "$created" | sed -n 's/.*"payment_id":"\([^"]*\)".*/\1/p')
[ -n "$payment_id" ] || fail "支払いを作れませんでした: $created"
completed=$(curl -fsS -X POST "$STUB/_stub/payments/$payment_id/complete" -H 'Content-Type: application/json' \
  -d '{"outcome":"succeeded"}')
event_id=$(echo "$completed" | sed -n 's/.*"event_id":"\([^"]*\)".*/\1/p')
[ -n "$event_id" ] || fail "通知を起こせませんでした: $completed"
record=""
for _ in $(seq 1 20); do
  record=$(curl -fsS "$STUB/_stub/deliveries" \
    | grep -oE "\"seq\":[0-9]+,\"event_id\":\"$event_id\",[^{]*\"signature\":\"[0-9a-f]+\"" | head -1 || true)
  [ -n "$record" ] && break
  sleep 0.5
done
[ -n "$record" ] || fail "通知の記録が見つかりません"
seq=$(echo "$record" | sed -n 's/^"seq":\([0-9]*\),.*/\1/p')
sent=$(echo "$record" | sed -n 's/.*"signature":"\([0-9a-f]*\)"$/\1/p')
tmp=$(mktemp -d)
curl -fsS "$STUB/_stub/deliveries/$seq/body" -o "$tmp/body"
recomputed=$(openssl dgst -sha256 -hmac "$secret" -r "$tmp/body" | cut -d' ' -f1)
echo "   本文: $(cat "$tmp/body")"
echo "   X-Signature（スタブが付けた値）: $sent"
echo "   openssl で再計算した値       : $recomputed"
[ -n "$sent" ] && [ "$sent" = "$recomputed" ] || fail "署名が一致しません"
ok "署名の独立検証が一致"
rm -rf "$tmp"
