#!/usr/bin/env bash
# 알림 설정 검증: 규칙 문법, 규칙 단위 테스트, Alertmanager 설정 문법, 라우팅.
# 서버와 같은 버전의 공식 이미지로 실행합니다(Docker 필요).
set -euo pipefail
cd "$(dirname "$0")"
PROM=prom/prometheus:v3.14.0
AM=prom/alertmanager:v0.35.1

echo "== promtool check rules"
docker run --rm -v "$PWD/prometheus:/w:ro" -w /w --entrypoint promtool "$PROM" check rules rules/csletter-alerts.yml

echo "== promtool test rules"
docker run --rm -v "$PWD/prometheus:/w:ro" -w /w/tests --entrypoint promtool "$PROM" test rules csletter-alerts.test.yml

secrets=$(mktemp -d)
trap 'rm -rf "$secrets"' EXIT
echo "https://discord.com/api/webhooks/0/check-only" > "$secrets/discord_webhook_url"
am() {
  docker run --rm \
    -v "$PWD/alertmanager/alertmanager.yml:/etc/alertmanager/alertmanager.yml:ro" \
    -v "$PWD/alertmanager/templates:/etc/alertmanager/templates:ro" \
    -v "$secrets:/etc/alertmanager/secrets:ro" \
    --entrypoint amtool "$AM" "$@"
}

echo "== amtool check-config"
am check-config /etc/alertmanager/alertmanager.yml

echo "== amtool config routes test"
expect() {
  local want=$1; shift
  local got; got=$(am config routes test --config.file=/etc/alertmanager/alertmanager.yml "$@")
  [[ "$got" == "$want" ]] || { echo "FAIL: $* -> $got (want $want)"; exit 1; }
  echo "ok: $* -> $got"
}
expect discord            service=csletter alertname=CSLetterDown
expect discord-no-resolve service=csletter alertname=CSLetterNoDeliverySucceeded
expect discord-no-resolve service=csletter alertname=CSLetterDeliveryNotStarted
expect discord-no-resolve service=csletter alertname=CSLetterDeliveryHeld
expect discord            service=csletter alertname=CSLetterSignupLimitNear
expect discord            service=csletter alertname=CSLetterGenerationDeferred
expect discord            service=csletter alertname=CSLetterLlmBillingLimit
expect blackhole          alertname=SomethingElse job=other-app

echo "== amtool template render"
am template render --template.glob='/etc/alertmanager/templates/*.tmpl' \
  --template.text='{{ template "csletter.title" . }}{{ template "csletter.message" . }}' >/dev/null
echo "ALL CHECKS PASSED"
