#!/usr/bin/env bash
# 見本の env.sample から .env を作り、空の秘密の値を乱数で埋める。すでに .env があれば何もしない。
set -euo pipefail
cd "$(dirname "$0")/.."
if [ -f .env ]; then
  echo ".env はすでにあります（上書きしません）"
  exit 0
fi
command -v openssl >/dev/null || { echo "openssl が見つかりません（.env は作っていません）" >&2; exit 1; }
rand() { openssl rand -hex 24; }
sed -e "s/^DB_PASSWORD=$/DB_PASSWORD=$(rand)/" \
    -e "s/^PAYMENT_WEBHOOK_SECRET=$/PAYMENT_WEBHOOK_SECRET=$(rand)/" \
    -e "s/^INITIAL_STAFF_PASSWORD=$/INITIAL_STAFF_PASSWORD=$(rand)/" \
    -e "s/^INITIAL_VENDOR_PASSWORD=$/INITIAL_VENDOR_PASSWORD=$(rand)/" \
    env.sample > .env.tmp
# 秘密の値が 1 つでも空なら作らない
if grep -qE '^(DB_PASSWORD|PAYMENT_WEBHOOK_SECRET|INITIAL_STAFF_PASSWORD|INITIAL_VENDOR_PASSWORD)=$' .env.tmp; then
  rm -f .env.tmp
  echo "秘密の値を作れませんでした（.env は作っていません）" >&2
  exit 1
fi
mv .env.tmp .env
echo ".env を作りました（職員・業者の初回パスワードは .env の INITIAL_*_PASSWORD にあります）"
