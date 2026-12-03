# CSLetter 모니터링

홈서버의 공용 모니터링 스택(`~/infra/monitoring`: Prometheus, Grafana, Loki, Alloy, cAdvisor)에 CSLetter를 연결합니다.

## 구성

| 대상 | 방식 |
|---|---|
| 지표 | 앱의 관리 포트 `8081`에서 `/actuator/prometheus`를 노출하고, Prometheus가 `proxy` 네트워크로 스크레이프합니다(`job="csletter"`). 공개 포트 `8080`(Traefik 대상)에는 actuator가 없습니다. |
| 로그 | `compose.prod.yaml`의 `logging*` 라벨을 Alloy가 읽어 Loki에 보냅니다(`{service="csletter"}`). |
| 컨테이너 자원 | 기존 cAdvisor 지표(`name="csletter-prod-app-1"`)를 씁니다. |
| 대시보드 | `grafana/dashboards/csletter.json`을 파일 프로비저닝으로 Grafana의 `CSLetter` 폴더에 올립니다. |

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
| `csletter_generation_jobs` | `status` | 토픽 생성 작업 상태 |
| `csletter_generation_attempts` | `status, stage, code` | 생성 시도 누적(실패 단계·코드별) |
| `csletter_llm_calls_today` | `kind=used\|reserved` | 오늘(KST) LLM 호출 사용·예약 |
| `csletter_llm_daily_limit`, `csletter_llm_calls_enabled` | | 설정값 |
| `csletter_llm_calls` | `role, status` | LLM 호출 누적 |
| `csletter_llm_tokens` | `role, model, type` | 토큰 누적(input, cached_input, output) |
| `csletter_deliveries` | `status` | 레터 발송 상태 |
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
