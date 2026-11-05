# 소규모 MVP 검증 — 2026-11-04

## 실제 실행 결과

Java 21.0.9 / 로컬 Docker Desktop / 별도 PostgreSQL 17 Testcontainers를 사용했다. 기존 Compose DB·사용자 데이터·홈서버는 사용하지 않았다.

```bash
JAVA_HOME=/Users/hyungyu/.sdkman/candidates/java/21.0.9-tem ./gradlew clean build --offline
```

**17 suites, 376 tests, failures=0, errors=0, skipped=0.** 기존 338개 시나리오에 38개를 추가했다. 기존 동작 중 의도적으로 바뀐 계약은 인증/구독의 필수 동의, 일반 회원 metrics 403, Flyway V6다. 기존 테스트의 입력·기대값을 해당 계약에 맞췄으며 테스트를 삭제하거나 skip하지 않았다. 첫 실행의 4개 실패는 스키마 버전 기대값(V1~V5)이었고 V6/업그레이드 두 버전 적용으로 수정 후 전체 통과했다.

| Suite | 개수 |
|---|---:|
| DomainIntegrationTest | 36 |
| AuthIntegrationTest | 32 |
| ResendAuthMailSenderTest | 5 |
| TrustedProxyIntegrationTest | 3 |
| EmailDeliveryIntegrationTest | 35 |
| EmailRenderingSecurityTest | 3 |
| ResendMailProviderTest | 16 |
| GenerationIntegrationTest | 31 |
| GenerationValidationTest | 55 |
| OpenAiLlmProviderTest | 24 |
| SourceRetrieverTest | 12 |
| MvpIntegrationTest | 20 |
| AutomationMailpitIntegrationTest | 1 |
| SchedulerConfigTest | 12 |
| SchedulerIntegrationTest | 51 |
| SubscriptionApiIntegrationTest | 33 |
| SubscriptionTest | 7 |
| 합계 | **376** |

XML은 `build/test-results/test/TEST-*.xml`, HTML은 `build/reports/tests/test/index.html`이다. live-llm 태그는 기본 suite에 포함되지 않으며 실행하지 않았다.

## 확인한 핵심 동작

- 개인정보/국외 이전/14세 확인 누락 거부, 동의 전 계정 없음, 소비 후 버전 저장, 이전 동의 없는 토큰 거부.
- 기존 인증 요청 제한·CSRF·세션/토큰 일회성·동시 가입, 전체 인증 요청 30회 제한.
- ResendAuthMailSender의 기존 Adapter 호출·발신자·Reply-To·분리된 멱등 키, Timeout 시 자동 재전송 없음, 차단 시 외부 호출 없음. HTTP 중 원문 토큰의 DB 저장 없음.
- 실제 Tomcat RemoteIpValve: 신뢰한 프록시의 IP/HTTPS 반영, 미신뢰 연결의 위조 X-Forwarded-For/Proto 무시, 위조된 왼쪽 주소 대신 검증한 오른쪽 실제 주소 사용.
- 신규 구독 동의 필수·동의 버전 저장, 기존 구독 CRUD/진도/요일 유지. 일반 회원 metrics 거부.
- 탈퇴 인증/CSRF/명시 확인, 진행 중 메일 409, 탈퇴 후 지연된 인증 발송 확보 거부, FK 관계·인증·payload 삭제, 콘텐츠/타인 보존, 과거 UUID 세션 거부, 재가입 차단 지문 유지.
- 인증 메일 Bounce의 구독 정지·동시 Delivered에 의한 Bounce 누락 방지·중복 이벤트 멱등 처리·학습 Delivery 미생성, 오래된 SENT payload 정리 후 진도/Revision 유지.
- DB 일일 quota의 동시 요청 한도, 서비스 객체 재생성 후 유지, KST 자정 초기화, 전체 중지 시 quota/HTTP 호출 없음, Billing 429 구분.
- import 반복 no-op·금지 Source 원자적 롤백·기존 Topic 변경 거부.
- V1~V6 Flyway/JPA validate, V4→V6 업그레이드 시 기존 진도/Revision/정지 보존·기존 차단 지문 이관·동의 NULL 유지.
- 기존 M4/M5/M6 실패·Backoff/소유권·UNKNOWN/REVIEW·중복 슬롯·콘텐츠 공백·요일·복구와 Mailpit SMTP HTML/Text Harness 회귀 통과.

## 로컬 컨테이너 검증

`docker build -t csletter:mvp-local .`로 실제 이미지를 만들었다. 테스트마다 별도 Docker network/PG를 만들고 테스트용 비실제 설정으로 prod 프로필 앱을 실행했다. Scheduler/실제 LLM 호출은 모두 false였다. 끝나면 해당 테스트 컨테이너·network만 제거했다.

- UID 10001, read_only=true, cap_drop ALL, /tmp tmpfs, 768MiB로 정상 부팅.
- 최초 V1~V6 적용, Health 200, `/` 200, `/privacy.html` 200, `/api/public/service-info` 200, `/api/me` 401.
- Production `/dev/generation` 비인증 HTTP는 401(보안 필터). 개발 Controller bean 제외는 기존 EmailRenderingSecurityTest가 확인한다. **401만으로 개발 Controller 미등록을 증명했다고 보고하지 않는다.**
- 같은 이미지 CLI로 example manifest import: 첫 2개 추가, 두 번째 0개 추가, 정상 종료. 수집·LLM·메일 호출 없음.
- `pg_dump -Fc` → 별도 새 임시 DB에 `pg_restore --no-owner --no-privileges --exit-on-error`: Topic 2개 복원 확인. 테스트용 복원 DB만 제거.
- 가짜 설정의 독립 임시 폴더에서 `docker compose ... config --quiet` 종료 0. Compose는 구성 문법 검증이며 실제 홈서버 Traefik 연결 검증이 아니다.
- 수정 정적 JS에 `node --check` 통과. 새 화면의 실제 브라우저 클릭 검증은 이번에 실행하지 않았다.

## 미검증·사용자 후속 작업

- 실제 OpenAI/Resend 호출·메일 수신함·서명 Webhook 외부 도착·유료 모델 품질/비용은 테스트하지 않았다.
- GitHub Actions/GHCR 게시, arm64/amd64 양쪽 CI 이미지, DNS/HTTPS/실제 Traefik IP와 접근 로그, 실제 홈서버 메모리·재부팅·배포·복원은 검증 전이다. 로컬 호스트 아키텍처의 이미지 빌드/기동만 확인했다.
- 실제 운영자·문의 수신함·Reply-To·Resend 계약/플랜·개인정보 보존과 백업 순환은 사용자가 설정·확인해야 한다. 법률 준수 인증을 의미하지 않는다.
- DB 복원 후 Provider 접수·탈퇴·차단 유실에 대한 운영자 확인은 수동이다. 모든 장애의 정확히 한 번 발송·무손실을 보장하지 않는다. 결과가 불명확하면 자동화를 켜지 않는다.
- Source example의 공식 URL을 실제 앱에서 수집하거나 실제 모델로 생성하지 않았다. 수집/품질은 작은 비용 한도로 별도 확인한다.

[배포·사용자 작업](DEPLOYMENT.md), [개인정보·동의 계약](PRIVACY.md)을 따른다.
