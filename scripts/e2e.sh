#!/usr/bin/env bash
# ブラウザでの通しの確認（Playwright）。compose の一式を作り直して 2 段で動かす。
#  1 段目: アプリの時計を 2027-04-20 10:00 にして、住民の申し込み → 支払い → 確定、職員の検索
#  2 段目: アプリだけを収集日 2027-05-07 9:00 の時計で起動し直して、業者の結果登録
# 注意: 初回パスワードから始めるため、DB（compose のボリューム）を消して作り直す。
# 使い方: scripts/e2e.sh   （.env が無ければ scripts/init-env.sh で作る。秘密の値は表示しない）
set -euo pipefail
cd "$(dirname "$0")/.."

[ -f .env ] || scripts/init-env.sh
set -a
# shellcheck disable=SC1091
. ./.env
set +a
export E2E_STAFF_PASSWORD="$INITIAL_STAFF_PASSWORD"
export E2E_VENDOR_PASSWORD="$INITIAL_VENDOR_PASSWORD"
export APP_CLOCK_MODE=TICKING

docker compose down -v --remove-orphans
APP_CLOCK_START=2027-04-20T10:00:00+09:00 docker compose up -d --build --wait

mvn_e2e() { ./mvnw -B -ntp -Pe2e -pl e2e test -Djacoco.skip=true "$@"; }

rm -rf e2e/target/surefire-reports
mvn_e2e -Dgroups=phase1 -Dsurefire.reportNameSuffix=phase1
APP_CLOCK_START=2027-05-07T09:00:00+09:00 docker compose up -d --wait app
mvn_e2e -Dgroups=phase2 -Dsurefire.reportNameSuffix=phase2
echo "OK: ブラウザでの通しの確認（住民・職員・業者、アクセシビリティ）"
