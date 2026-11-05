# 검증 기록

이 문서는 과거 실행 결과와 미검증 범위를 모은 기록이다. 문서 정리 시 테스트·배포를 다시 실행하지 않았으며, 과거 통과 개수를 현재 코드의 전체 테스트 결과로 간주하지 않는다. 이후 실행 결과는 이 파일에 날짜와 범위를 구분해 추가한다. 별도 Milestone 보고서·전달용 문서·화면 캡처를 계속 만들지 않는다.

## 실행 방법과 근거

JDK 21과 Docker Engine에서 `./gradlew clean build`를 실행한다. PostgreSQL 통합 테스트와 자동화 SMTP 검증은 전용 Testcontainers PostgreSQL 17/Mailpit을 사용하며 기존 Compose DB·홈서버에 접속하지 않는다. Docker가 없으면 통합 테스트 통과로 보고하지 않는다.

- HTML 보고서: `build/reports/tests/test/index.html`
- 테스트 수·실패·오류·스킵 근거: `build/test-results/test/TEST-*.xml`
- 유료 `live-llm` 태그는 기본 테스트에서 제외한다. 실제 호출은 LETTER_GENERATION.md의 명시적 opt-in 절차만 사용한다.
- local 수동 흐름은 README, 계약은 각 기능 문서, 운영 확인은 DEPLOYMENT.md를 따른다.

## 이전 전체 검증 기록

아래 수치는 해당 날짜의 전체 실행이며 서로 더하지 않는다. 각 최종 결과의 실패·오류·스킵은 0이다. 기본 테스트에서 제외한 유료 live-llm은 별도 미실행이다.

| 날짜(KST) | 범위 | 통과 | 확인한 핵심 내용 |
| --- | --- | ---: | --- |
| 2026-10-09 | M1 도메인 | 43 | PostgreSQL 통합 36 + 순수 도메인 7. 개인 진도·중간 삽입·ARCHIVED·고정 Revision·중복/동시성·V1/JPA validate·Health |
| 2026-10-09 | M2 인증 | 69 | 기존 43 + 인증/HTTP 26. 동일 브라우저 바인딩·토큰 1회/만료·계정 upsert 롤백·CSRF·세션/로그아웃·요청 제한·메일 실패 revoke |
| 2026-10-10 | M3 구독 | 102 | 기존 69 + API 33. 요일/오류·본인 소유권·동시 생성/교체·멱등 정지/재개·적용 경계·Delivery/Revision/watermark 보존 |
| 2026-10-11 | M4 이메일 | 156 | 기존 102 + 이메일 통합 35/Provider 16/렌더링 3. HTML/Text·고정 요청/키·5회/23시간·429·UNKNOWN/REVIEW·서명/역순 Webhook·차단 |
| 2026-10-11 | M5 생성 | 274 | 기존 156 + 생성 통합 31/규칙 55/OpenAI Mock 20/수집기 12. 4회/보류·소유권 복구·늦은 공개 차단·원자적 공개·발송 공백·기존 이력 보존 |
| 2026-10-11 | M6 예약/복구 | 338 | 기존 274 + 슬롯 통합 51/설정 12/SMTP Harness 1. KST 시간·첫 1분·중복 슬롯·고정 대상·부분 복구·쿨다운·기본 비활성화 |
| 2026-11-04 | 소규모 MVP | 376 | 17 suites, 기존 338 + 38. 동의·탈퇴/보존·정확한 프록시 신뢰·DB 일일 quota·import·V4→V6 업그레이드 및 기존 회귀 |

### 로컬 앱·실제 자료·SMTP 확인

- M1~M5에서 해당 시점 Flyway/JPA validate·로컬 JAR/Health를 확인했다. M2~M5 브라우저 인증은 실제 로컬 Mailpit, M3는 생성→요일 변경→PAUSED 중 변경→재개→로그아웃을 확인했다.
- M4는 로컬 Mailpit에서 실제 HTML/텍스트·구독 정지·개발 발송 상태를 확인했다. 실제 Resend/외부 수신함 전달 증거는 아니다.
- M5는 Fake LLM/Fixture Source로 개발 Topic 2개를 공개하고 기존 Delivery 2건의 ID/Letter/Revision/status 보존을 확인했다. 별도 smoke 실행에서 Oracle Java 21 Deque 공식 문서를 LIVE로 12,000자 수집했다. 이것은 실제 OpenAI 생성·사실 정확성 검증이 아니다.
- M6는 임시 PostgreSQL·실제 임시 Mailpit SMTP·Fake LLM·고정 Clock·RANDOM_PORT 앱으로 가상 월/수 생성→발송을 실행했다. 콜백/Recovery 반복 뒤 Letter/SENT/메일 각 2개, Mailpit HTML/Text와 Health를 확인했다. OS 시각 변경·실제 프로세스 kill·장기 벽시계 검증은 하지 않았다.
- M6 시점 metrics 접근 결과는 이후 MVP의 일반 사용자 HTTP 거부 정책으로 변경됐다. 현재 정책은 SCHEDULER.md/DEPLOYMENT.md를 따른다.

### MVP 세부 근거와 한계

2026-11-04 전체 suites의 개수: DomainIntegration 36, AuthIntegration 32, ResendAuthMailSender 5, TrustedProxyIntegration 3, EmailDeliveryIntegration 35, EmailRenderingSecurity 3, ResendMailProvider 16, GenerationIntegration 31, GenerationValidation 55, OpenAiLlmProvider 24, SourceRetriever 12, MvpIntegration 20, AutomationMailpitIntegration 1, SchedulerConfig 12, SchedulerIntegration 51, SubscriptionApiIntegration 33, Subscription 7. 합계 376이다.

동의 전 계정 미생성/버전 저장, 소비·동시 인증·요청 제한, 미신뢰 X-Forwarded-For/Proto 거부와 신뢰한 오른쪽 주소 판별, 탈퇴 409·FK/인증/payload 삭제·타인 보존·이전 UUID 세션 거부·차단 지문 유지, Bounce 우선/중복 이벤트, 오래된 SENT 원문 정리 후 진도 보존을 확인했다. quota는 동시 요청·서비스 재생성·KST 자정·중지·Billing 429, import는 반복 no-op·금지 Source 롤백·기존 Topic 변경 거부, 업그레이드는 V4→V6에서 기존 진도·Revision·PAUSED·차단/동의 NULL 보존을 검증했다.

당시 로컬 아키텍처 Docker 이미지와 전용 network/임시 PostgreSQL로 prod 설정을 검증했다. UID 10001·read-only·cap_drop ALL·/tmp tmpfs·768MiB·V1~V6·공개 경로/비로그인 401·example import 첫 2개/재실행 0개·임시 DB dump/restore Topic 2개·가짜 환경 Compose config를 확인했다. 개발 URL의 HTTP 401만으로 개발 Controller 미등록을 증명하지 않으며 bean 제외는 별도 테스트 근거다. 실제 홈서버·Traefik·양쪽 아키텍처·외부 Provider 검증은 아니다.

## 최근 변경별 검증

### 2026-11-05 사용자 화면

- `bootJar`, 사용자 JS 5개 `node --check`, HTML 7개 ID/main/h1·로컬 참조 70개·inline script/style 미사용, `git diff --check` 통과.
- Chrome 데스크톱/390px 모바일 및 320px 홈·로그인 완료·구독의 가로 넘침 확인. 임시 가짜 API로 링크 요청→확인→구독 시작→정지→PAUSED 중 요일 저장→재개→로그아웃, 오류·누락 링크·탈퇴 체크·FAQ를 확인했다.
- 실제 Spring Security/DB 브라우저 통합·외부 발송·실제 탈퇴는 하지 않았다. 초기 JUnit 시도는 캐시 잠금 접근 제한으로 시작하지 못했으며 이 작업의 JUnit 통과 수는 없다.

### CI 설정 변경

로컬 Java 21 `bootJar`(기존 출력 재사용), `actionlint v1.7.12`, artifact 이름/JAR 경로·게시 선행 조건/권한·CI와 기본 Docker target 의존 관계·실행 JAR manifest/클래스 정적 검사 통과. 로컬 Docker 데몬 미실행으로 변경 후 멀티플랫폼 이미지·artifact 전달·GHCR 게시·캐시 적중은 확인하지 못했다. 속도 개선 수치는 측정하지 않았다. 구조는 DEPLOYMENT.md를 따른다.

### 2026-11-06 이메일 디자인

Java 21에서 다음 선택 실행과 `bootJar`가 성공했다. **12개 통과, 실패·오류·스킵 0**이며 전체 테스트 결과와 합산하지 않는다.

```bash
./gradlew --offline test \
  --tests 'dev.csletter.auth.AuthEmailRenderingTest' \
  --tests 'dev.csletter.auth.ResendAuthMailSenderTest' \
  --tests 'dev.csletter.email.EmailRenderingSecurityTest' bootJar
```

- AuthEmailRenderingTest 3: HTML 문자/따옴표 escape·동일 fragment·UTF-8 HTML/텍스트 MIME·전송 실패 원문 비노출.
- ResendAuthMailSenderTest 5: HTML 추가 후에도 발신자/Reply-To·태그/키·차단·오류/제한 계약 유지.
- EmailRenderingSecurityTest 4: 위험 HTML/URL 차단·서명/만료·prod 개발 bean 제외·표/코드/인용/텍스트 출처·one-click 헤더 보존.

Mock 전송과 메모리 MIME만 사용하고 DB·실제 SMTP·Resend·OpenAI는 호출하지 않았다. Java 렌더러의 가짜 샘플을 Chrome 800px/390px에서 확인했고 뉴스레터는 320px 가로 넘침도 확인했다. 이후 전체 발송 경로 점검은 코드 확인만 했으며 사용자의 직접 확인 요청 이후 실제 디자인 검증은 추가 실행하지 않았다.

### 2026-11-06 정식 커리큘럼 v1.2

- 확정 ZIP의 `topics_v1.2_part1.json`~`part4.json`만 `curriculum/`에 바이트 변경 없이 추가했다. 각 100개, 33,825/33,248/33,984/35,379 bytes이며 20개 분류 각 20개·고유 UUID 400개·고유 sortOrder 1000~400000을 확인했다. ZIP 전체 검토 JSON과도 내용이 일치한다.
- 현재 Importer의 필드·문자열 길이·SourcePolicy HTTPS 호스트 제한과 호환된다. Importer/도메인/API/DB 스키마/서비스 설정은 변경하지 않았다. 기존 예시의 첫 2개는 동일 UUID·다른 분류명이므로 이미 예시를 Import한 DB에서는 변경 거부가 정상이다. 데이터를 수정하지 않고 DEPLOYMENT에 충돌 조건을 기록했다.
- Java 21.0.9에서 `./gradlew --offline test --tests 'dev.csletter.subscription.SubscriptionTest' build` 성공: **7개 통과, 실패·오류·스킵 0**. 테스트 소스 전체 컴파일·JAR 패키징 성공(일부 기존 출력 재사용), `git diff --check` 통과. 로컬 Docker 데몬 미실행으로 PostgreSQL 통합 테스트는 로컬에서 실행하지 않았다.
- 기존 MvpIntegrationTest에 정식 파일 Import/재실행/400개 질문·분류·UUID·순서·출처 보존/Letter·생성·발송 미실행 검증 1개를 추가했다. 실제 PostgreSQL 실행 결과는 Push 후 GitHub Actions에서 확인하며 로컬 7개와 합산하지 않는다. Actions/GHCR 결과는 해당 커밋의 실행 로그를 기준으로 별도 확인한다.
- 실제 URL HTTP 접근성·출처 적합성·유료 OpenAI·외부 Resend·홈서버 배포·운영 Import는 수행하지 않았다. 홈서버 작업은 사용자 전용이다.

## 미검증·운영 확인

위 기록은 현재 CI 성공이나 운영 상태의 증거가 아니다. 실제 OpenAI/Resend 호출·Gmail/Outlook/Apple Mail 실수신과 dark mode·외부 Webhook·유료 모델 품질/비용, 최신 CI/GHCR·양쪽 CPU 이미지, DNS/HTTPS/실제 Traefik·문의/Reply-To 수신·실제 계약과 개인정보 보존·홈서버 배포/재부팅·백업/복원은 독립적으로 확인해야 한다. 대규모 부하·장기 DB 장애·다중 인스턴스·외부 exactly-once·무손실도 보장하지 않는다.

사용자 수행 절차는 [DEPLOYMENT.md](DEPLOYMENT.md), 개인정보/탈퇴 경계는 [PRIVACY.md](PRIVACY.md)를 따른다. 디자인·실수신 검증은 사용자가 직접 진행한다.
