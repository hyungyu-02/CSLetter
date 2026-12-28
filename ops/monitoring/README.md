# CSLetter 모니터링

홈서버의 공용 모니터링 스택(`~/infra/monitoring`: Prometheus, Grafana, Loki, Alloy, cAdvisor)에 CSLetter를 연결합니다.

## 구성

| 대상 | 방식 |
|---|---|
| 지표 | 앱의 관리 포트 `8081`에서 `/actuator/prometheus`를 노출하고, Prometheus가 `proxy` 네트워크로 스크레이프합니다(`job="csletter"`). 공개 포트 `8080`(Traefik 대상)에는 actuator가 없습니다. |
| 로그 | `compose.prod.yaml`의 `logging*` 라벨을 Alloy가 읽어 Loki에 보냅니다(`{service="csletter"}`). |
| 컨테이너 자원 | 기존 cAdvisor 지표(`name="csletter-prod-app-1"`)를 씁니다. |
| 대시보드 | `grafana/dashboards/csletter.json`을 파일 프로비저닝으로 Grafana의 `CSLetter` 폴더에 올립니다. |
| 알림 | Prometheus 알림 규칙(`prometheus/rules/csletter-alerts.yml`)을 평가하고, Alertmanager가 Discord 웹훅으로 보냅니다. 아래 [운영 알림](#운영-알림) 참고. |

## 앱이 내보내는 서비스 지표

`ServiceMetrics`가 60초(`CSLETTER_METRICS_REFRESH_MS`)마다 DB를 집계해 게이지로 노출합니다. 라벨에는 상태 코드처럼 개수가 정해진 값만 쓰고, 사용자 식별자나 이메일은 넣지 않습니다. 누적 지표는 DB 기준이라 앱을 재시작해도 값이 이어집니다.

| 지표 | 라벨 | 의미 |
|---|---|---|
| `csletter_users` | `state` | 인증/미인증 사용자 |
| `csletter_subscriptions` | `status` | ACTIVE/PAUSED 구독 |
| `csletter_subscription_weekdays` | `weekday` | 요일별 활성 구독 |
| `csletter_topics`, `csletter_letters` | `status` | 커리큘럼·레터 상태 |
| `csletter_content_runway` | `stat=min\|max` | 활성 구독자가 아직 받지 않은 ACTIVE 레터 수 |
| `csletter_generation_head` | `field` | 생성을 막고 있는 맨 앞 토픽의 `sort_order`, `cycle`, `attempts`, `first_attempt_timestamp`, `retry_timestamp` |
| `csletter_generation_head_failure` | `job_status, stage, code` | 맨 앞 토픽 생성 작업의 마지막 실패 단계·코드(기록이 있을 때만 1). 생성 알림 문구에 원인을 싣는 데 씁니다 |
| `csletter_generation_jobs` | `status` | 토픽 생성 작업 상태 |
| `csletter_generation_attempts` | `status, stage, code` | 생성 시도 누적(실패 단계·코드별) |
| `csletter_llm_calls_today` | `kind=used\|reserved` | 오늘(KST) LLM 호출 사용·예약 |
| `csletter_llm_daily_limit`, `csletter_llm_calls_enabled` | | 설정값 |
| `csletter_llm_calls` | `role, status` | LLM 호출 누적 |
| `csletter_llm_tokens` | `role, model, type` | 토큰 누적(input, cached_input, output) |
| `csletter_deliveries` | `status` | 레터 발송 상태 |
| `csletter_auth_global_requests`, `csletter_auth_global_limit` | - | 현재 15분 구간의 전체 로그인 메일 요청 수와 상한(`AUTH_GLOBAL_LIMIT`) |
| `csletter_dispatch_outcomes` | `outcome, failure` | 프로바이더 발송 결과 누적 |
| `csletter_email_events` | `type` | Resend 웹훅 이벤트 누적 |
| `csletter_email_suppressions` | `reason` | 수신 억제 사용자 |
| `csletter_metrics_refresh_timestamp_seconds` | | 마지막 집계 성공 시각 |

이 밖에 Spring Boot 기본 지표(HTTP, JVM, Hikari)와 기존 `csletter_automation_*` 게이지가 함께 나갑니다. 모든 지표에는 `application="csletter"` 태그가 붙습니다.

## 서버 적용 절차 (최초 1회)

```bash
cd ~/infra/monitoring
# 1) Prometheus 스크레이프 대상 추가: prometheus/csletter-scrape.yml 내용을 prometheus.yml의 scrape_configs에 붙인 뒤
docker compose restart prometheus
# 2) Grafana 대시보드 프로비저닝
mkdir -p grafana/provisioning/dashboards grafana/dashboards/csletter
cp <repo>/ops/monitoring/grafana/provisioning/dashboards/csletter.yaml grafana/provisioning/dashboards/
cp <repo>/ops/monitoring/grafana/dashboards/csletter.json grafana/dashboards/csletter/
# compose.yaml의 grafana에 두 볼륨을 추가합니다:
#   - ./grafana/provisioning/dashboards:/etc/grafana/provisioning/dashboards:ro
#   - ./grafana/dashboards:/var/lib/grafana-dashboards:ro
docker compose up -d grafana
```

대시보드를 고칠 때는 이 저장소의 JSON을 수정해 서버에 복사합니다. Grafana는 60초 안에 다시 읽습니다. 프로비저닝된 대시보드는 UI에서 저장할 수 없습니다. UI에서 실험하려면 "Save as"로 사본을 만드세요.

## 운영 알림

Prometheus가 1분마다 규칙을 평가하고, 발생한 알림을 Alertmanager가 Discord 채널로 보냅니다. 앱의 메일(Resend)과 경로를 분리해, 메일 쪽 장애가 나도 알림은 받을 수 있게 했습니다. 공용 스택이라 `service="csletter"` 라벨이 붙은 알림만 Discord로 보내고 나머지는 버립니다.

| 알림 | 조건 | 대기(`for`) | 반복 | 심각도 |
|---|---|---|---|---|
| `CSLetterDown` | `up{job="csletter"} == 0` 또는 대상 없음 | 5m | 1h | critical |
| `CSLetterMetricsStale` | 마지막 DB 지표 집계가 600초 넘게 지남 | 5m | 1h | warning |
| `CSLetterDeliveryNotStarted` | 평일 09:00(KST) 이후 마지막 DELIVERY 실행이 오늘 08:00 이전 | 15m | 6h | critical |
| `CSLetterNoDeliverySucceeded` | 오늘 요일 활성 구독이 있는데 09:00~11:00(KST)에 최근 4시간 SENT 증가 0 | 15m | 6h | critical |
| `CSLetterDeliveryHeld` | 재시도를 마치고 멈춘 발송(`EXHAUSTED`·`REVIEW`·`PERMANENT`)이 최근 1시간에 늘어남 | 없음 | 6h | warning |
| `CSLetterSignupLimitNear` | 15분 로그인 메일 요청 ≥ 전체 상한의 70% | 1m | 12h | warning |
| `CSLetterGenerationRetrying` | 맨 앞 대기 토픽의 생성 시도 ≥ 3 | 30m | 12h | warning |
| `CSLetterGenerationDeferred` | DEFERRED 생성 작업 또는 DEFERRED 토픽 > 0 | 10m | 12h | critical |
| `CSLetterLlmBillingLimit` | 맨 앞 토픽의 마지막 실패 코드가 `LLM_BILLING_LIMIT`(OpenAI 크레딧·지출 한도 소진) | 1m | 12h | critical |
| `CSLetterContentRunwayEmpty` | 활성 구독이 있고 런웨이 최솟값 ≤ 0 | 1h | 24h | warning |
| `CSLetterAutomationFailure` | `csletter_automation_failure == 1` | 5m | 24h | warning |
| `CSLetterLlmDailyLimitReached` | 오늘 LLM `used` ≥ 하루 한도(호출 활성화 시) | 5m | 24h | warning |

- 시간 조건은 `time() + 32400`(KST)으로 계산하는 기록 규칙 `csletter:kst_*`, `csletter:today_active_subscriptions`를 씁니다.
- 발송 두 알림과 `CSLetterDeliveryHeld`는 시간이 지나면 저절로 해제되므로 "해결됨" 메시지를 보내지 않습니다(`discord-no-resolve`).
- `CSLetterGenerationRetrying`, `CSLetterGenerationDeferred` 문구에는 `csletter_generation_head_failure`를 조회해 `마지막 실패: 단계 / 코드`를 덧붙입니다. 크레딧 소진이면 `CSLetterLlmBillingLimit`가 충전 방법과 함께 따로 옵니다.
- LLM 한도는 `reserved`(진행 중 시도의 예약분)를 빼고 실제 사용량만 봅니다. 예약분 때문에 일시적으로 한도에 닿는 경우가 있기 때문입니다.
- `csletter_automation_failure`는 앱 메모리 값이라 한 번 오류가 나면 재시작 전까지 1로 남습니다. 그래서 반복 간격을 24시간으로 잡았습니다.

### 레터 생성 알림 (앱에서 직접 전송)

장애 알림과 별개로, 앱이 레터 생성·검증을 통과해 공개한 직후 그 레터의 **제목과 본문 전체**를 Discord로 보냅니다(`dev.csletter.notify`). 지표에는 제목·본문을 담을 수 없어 Alertmanager가 아니라 앱이 보냅니다.

- 설정: `.env.production`의 `DISCORD_LETTER_WEBHOOK_URL`. 비워 두면 보내지 않습니다. 장애 알림 채널과 섞이지 않게 별도 채널(예: `#letters`)의 웹훅을 권장합니다.
- 형식: 첫 메시지에 제목·토픽 번호·카테고리·생성 시도·본문 길이, 본문은 3900자 단위로 나눠 이어 보냅니다(Discord 임베드 설명 한도 4096자). 코드 블록이 나뉘면 닫고 다시 엽니다.
- 안전: LLM이 쓴 본문에 `@everyone` 등이 있어도 아무도 호출하지 않도록 `allowed_mentions`를 비웁니다. 웹훅 URL은 로그에 남기지 않습니다.
- 실패 처리: 알림은 부가 기능이라 실패해도 레터 생성·발송에 영향이 없습니다. 429는 한 번 재시도하고, 결과는 `csletter_notify_discord_messages_total{result="sent|failed"}`와 로그(`Discord letter notification ...`)에 남습니다.
- 시각: 생성 스케줄이 평일 02:00(KST)이라 알림도 그 무렵 옵니다.

### 검증

```bash
ops/monitoring/check-alerting.sh
```

서버와 같은 버전의 공식 이미지로 `promtool check rules`, `promtool test rules`(`prometheus/tests/csletter-alerts.test.yml`: 평일·주말·판정 시각 전후, 대기 시간 경계), `amtool check-config`, 라우팅, 템플릿 렌더링을 확인합니다. 테스트 시계 0은 1970-01-01 목요일 09:00 KST입니다.

### 서버 적용 절차 (최초 1회)

비밀값은 저장소에 두지 않습니다. Discord 웹훅 URL은 서버의 `alertmanager/secrets/discord_webhook_url` 파일(권한 600)에만 둡니다.

```bash
cd ~/infra/monitoring
mkdir -p prometheus/rules alertmanager/templates alertmanager/secrets alertmanager/data
cp <repo>/ops/monitoring/prometheus/rules/csletter-alerts.yml prometheus/rules/
cp <repo>/ops/monitoring/alertmanager/alertmanager.yml alertmanager/
cp <repo>/ops/monitoring/alertmanager/templates/csletter.tmpl alertmanager/templates/
# 웹훅 URL은 편집기로 직접 넣습니다(셸 기록에 남기지 않기).
install -m 600 /dev/null alertmanager/secrets/discord_webhook_url && ${EDITOR:-vi} alertmanager/secrets/discord_webhook_url
# prometheus/csletter-alerting.yml 내용을 prometheus.yml 최상위에 추가하고,
# alertmanager/compose.alertmanager.yaml 내용을 compose.yaml에 반영한 뒤:
docker compose up -d prometheus alertmanager
```

규칙만 바꿀 때는 파일을 복사한 뒤 `docker kill -s HUP prometheus`로 다시 읽습니다(`--web.enable-lifecycle`은 꺼져 있습니다). Alertmanager 설정도 `docker kill -s HUP alertmanager`로 다시 읽습니다.

### 알림 경로 확인

```bash
# 가짜 알림 1건 → Discord 도착 확인(앱·규칙과 무관)
docker exec alertmanager amtool --alertmanager.url=http://localhost:9093 alert add CSLetterTestAlert \
  service=csletter severity=info --annotation=summary="테스트 알림" --annotation=description="Alertmanager→Discord 경로 확인"
docker exec alertmanager amtool --alertmanager.url=http://localhost:9093 alert query
```

### 한계

- 홈서버 전체, Prometheus, Alertmanager가 함께 죽으면 알림이 오지 않습니다. 외부 하트비트(데드맨 스위치)는 아직 없습니다.
- `CSLetterNoDeliverySucceeded`는 "오늘 보낼 대상 수" 지표가 없어 요일별 활성 구독 수로 대신 판정합니다. 일시정지·수신 억제·미인증 구독자만 있는 날에는 오탐할 수 있습니다.
- `csletter_automation_failure`는 재시작하면 0이 되어, 재시작 전 오류 이력이 사라집니다.
- 발송은 공휴일에도 평일 스케줄을 따르므로, 알림도 공휴일을 구분하지 않습니다.
