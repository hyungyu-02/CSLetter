# CSLetter

백엔드 개발자와 클라우드·인프라 엔지니어 취업 준비생에게 선택한 평일마다 CS 면접 질문과 해설을 하나씩 이메일로 제공하는 서비스입니다.

**Milestone 1~6 구현:** 핵심 도메인·개인 진도, Magic Link·세션 인증, 본인 구독 관리, Letter HTML/텍스트 메일·Resend adapter·Mailpit·안전한 재시도·서명 Webhook·구독 정지 링크. LLM 자료 수집·Writer/Reviewer·규칙 검증·안전한 공개까지 구현했습니다. KST 평일 02:00 생성·08:00 발송과 30초 복구 점검도 제공합니다. 자동 실행 기본값은 모두 false이며, 이번 검증에서 실제 OpenAI·Resend를 호출하거나 운영 배포하지 않았습니다.

## 기술 스택

Java 21 · Spring Boot 3.5.16 · Spring Security 6.5.11 · Spring MVC/JPA/Mail · PostgreSQL 17 · Flyway · Gradle 8.14.6 Wrapper · JUnit 5 · Testcontainers · Docker Compose · Actuator · 로컬 Mailpit.

- [Spring Boot 3.5 공식 호환성](https://docs.spring.io/spring-boot/3.5/system-requirements.html): Java 21 및 Gradle 8 지원. JUnit 5를 사용하는 안정 3.5 계열을 선택했습니다.
- Spring 라이브러리 버전은 Spring Boot BOM으로 관리하며 CommonMark 0.30.0, jsoup 1.23.2, Svix 2.8.0은 명시합니다. Wrapper에는 공식 배포 체크섬을 고정합니다.
- DB 변경은 Flyway만 수행하고 JPA는 `ddl-auto: validate`로 매핑을 확인합니다.

## 로컬 실행

필수: **JDK 21**, Docker Engine/Desktop, Compose v2. 별도 Gradle 설치는 필요하지 않습니다.

```bash
java -version
# .env가 없다면 생성합니다. 기존 파일이 있으면 신규 항목만 추가하세요.
test -f .env || cp .env.example .env
docker compose up -d --wait postgres mailpit

# .env는 Compose가 읽습니다. bootRun에는 셸 환경변수로 내보내야 합니다.
set -a
source .env
set +a
./gradlew bootRun
```

SDKMAN에 Java 21이 설치되어 있다면 해당 터미널에서 `sdk use java 21.0.9-tem` 등 **자신의 설치 버전**을 선택하세요. IDE의 Gradle JVM도 21로 지정합니다. 전역 Java 설정을 바꿀 필요는 없습니다.

별도 터미널에서:

```bash
curl --fail http://localhost:8080/actuator/health
# 기대 응답: {"status":"UP"}
```

기본 DB 포트는 `127.0.0.1:55432`, 앱 포트는 `8080`입니다. 포트 충돌 시 `.env`의 `POSTGRES_PORT`와 `DB_URL`을 함께 바꾸고 앱은 `SERVER_PORT`로 바꿉니다. 이 파일의 자격 증명은 로컬 예시이며 운영에 사용하지 않습니다.

첫 기동 시 V1~V6, 기존 DB에는 미적용 버전만 적용됩니다. 사용자·콘텐츠를 자동으로 넣지 않으며 개발 Fixture는 명시적으로 요청할 때만 만듭니다. 인증 화면은 `/auth/index.html`입니다.

## 로컬 가입·로그인 확인

1. [가입 및 로그인](http://localhost:8080/auth/index.html)에서 개인정보 수집·이용, 국외 이전, 만 14세 이상 확인 후 테스트 이메일로 링크를 요청합니다.
2. [Mailpit](http://localhost:18025)에서 인증 메일을 열고, 링크를 **요청한 같은 브라우저**에서 엽니다.
3. 확인 화면의 로그인 버튼을 누르면 이메일 인증과 계정 생성/로그인이 완료됩니다.
4. **구독 설정하기** 링크에서 월~금 요일을 선택하고 학습 이메일 수신에 동의한 뒤 구독을 시작합니다. 요일 저장·일시정지·재개를 확인하세요.
5. 로그인 화면에서 로그아웃합니다. 다시 `GET /api/me`와 구독 API 요청 시 401을 반환합니다.

로컬 메일은 Mailpit에만 보관되며 실제 수신함으로 나가지 않습니다. 회원가입으로 Subscription을 생성하지 않습니다. 앱과 메일 링크에는 같은 호스트·포트를 사용하세요. `localhost`와 `127.0.0.1`을 혼용하면 브라우저 세션이 달라집니다.

`.env.example`에 `AUTH_BASE_URL`, `MAILPIT_SMTP_PORT`, `MAILPIT_UI_PORT`를 추가했습니다. 앱 포트를 바꾸면 `AUTH_BASE_URL`도 같은 주소로 바꾸세요. SMTP 기본 포트는 11025입니다. [API·보안·실행 계약](docs/AUTH.md)을 참조하세요.

구독 설정 화면: [http://localhost:8080/subscription/index.html](http://localhost:8080/subscription/index.html). 로그인 전에는 안내만 표시하며 개인 정보 API는 401을 반환합니다. 정기 자동 실행은 기본 비활성화입니다. 활성화 및 가상 시간 전체 테스트는 아래 자동화 절차를 따릅니다.

## Mailpit에서 Letter 확인

1. `csletter-demo@example.com`으로 위 Magic Link 흐름을 통해 로그인합니다.
2. [개발용 메일 화면](http://localhost:8080/dev/email)에서 **테스트 Fixture 준비** → **다음 Letter 발송**을 누릅니다.
3. Mailpit에서 `[CSLetter]` 메일을 열어 HTML·Text와 휴대폰 보기를 확인합니다.
4. 메일 하단 **구독 일시정지** 링크를 열고 확인 버튼을 누르면 PAUSED가 됩니다. 구독 설정에서 재개할 수 있습니다.
5. 발송 상태 확인·Delivery ID 재시도 버튼은 본인 테스트 기록만 다룹니다. 재시도 대기 시간은 우회하지 않습니다.

이 기능은 local/test의 Mailpit 전용이며 prod에서는 화면·API가 등록되지 않습니다. 일반 계정은 사용할 수 없고, 테스트 계정에 기존 구독·발송 이력이 있으면 Fixture로 변경하지 않습니다. 기존 커리큘럼이 있으면 사용하며 빈 경우에만 예시 Letter 두 개를 추가합니다. 테스트 발송은 요일과 무관하게 본인 테스트 진도를 진행합니다. 이미 SENT인 예시는 재발송하지 않으며, 처음부터 반복할 별도 로컬 DB 실행 방법은 EMAIL_DELIVERY 문서에 있습니다.

local은 API Key 없이 Mailpit만 사용합니다. 그 외 기본 Provider는 `disabled`입니다. Resend 연결값·Webhook·재시도 및 장애 한계는 [EMAIL_DELIVERY.md](docs/EMAIL_DELIVERY.md)를 참조하세요. Magic Link 전송은 기존 local Mailpit 흐름을 유지하며 prod 인증 메일은 같은 Resend Adapter로 연결했습니다. 실제 계정/도메인/발송은 미검증이며 배포 준비는 [DEPLOYMENT.md](docs/DEPLOYMENT.md)를 따릅니다.

## 로컬 콘텐츠 생성 확인

1. `csletter-demo@example.com`으로 로그인합니다.
2. [개발용 생성 화면](http://localhost:8080/dev/generation)에서 **테스트 Topic 준비**를 누릅니다.
3. **지정 Topic 생성** 또는 **다음 Topic 생성** → **결과 확인** → **발행 Revision 확인** 순서로 확인합니다.

기존 데이터를 보존하며 뒤에 개발 Topic 두 개와 Source Fixture를 추가합니다. 외부 API 없이 Fake Writer/Reviewer와 코드 검증을 실행하고, 통과한 경우만 ACTIVE Letter와 Revision 1을 공개합니다. 반복 요청은 기존 상태를 반환하며 Delivery를 만들거나 메일을 보내지 않습니다. 자료는 FIXTURE로 표시하므로 실제 수집·모델 품질 검증과 혼동하지 마세요.

실제 문서 수집·OpenAI 설정·실패 Backoff·보류/복구·개발 API·명시적 유료 테스트는 [LETTER_GENERATION.md](docs/LETTER_GENERATION.md)를 따릅니다. local Provider는 fake로 고정되며, nonlocal은 기본 disabled입니다. 모델은 `LETTER_WRITER_MODEL`/`LETTER_REVIEWER_MODEL`로 명시적으로 선택합니다.

## 빌드와 테스트

Docker Engine을 실행한 상태에서:

```bash
./gradlew clean build
```

도메인·인증·구독·이메일 통합 테스트는 Compose DB와 별개의 임시 PostgreSQL 17 컨테이너를 띄웁니다. Flyway·실제 SQL/JPA·도메인·인증·동시성·HTTP를 검증하며 Docker가 없으면 실패합니다. 테스트는 Fake Provider·loopback HTTP 서버를 사용하여 외부 Resend/OpenAI를 호출하지 않습니다. 실제 LLM 테스트는 기본 빌드에서 제외됩니다. 전체 자동화 테스트는 임시 Mailpit도 띄워 실제 SMTP와 HTML/텍스트를 검증합니다. Compose Mailpit과 기존 DB를 사용하지 않습니다.

```bash
# 순수 도메인 테스트만 실행할 때는 Docker가 필요하지 않습니다.
./gradlew test --tests 'dev.csletter.subscription.SubscriptionTest'
```

테스트 보고서: `build/reports/tests/test/index.html`, JUnit XML: `build/test-results/test/`. 2026-11-04 전체 376개 통과와 이후 변경별 선택 검증 결과는 [검증 기록](docs/VERIFICATION.md)에 구분해 두었습니다. 과거 통과 수는 현재 코드의 전체 테스트 결과를 뜻하지 않습니다.

패키지된 앱 실행:

```bash
./gradlew bootJar
java -jar build/libs/csletter-0.1.0-SNAPSHOT.jar
```

앱 중지는 `Ctrl+C`, 로컬 DB·메일 중지는 `docker compose stop postgres mailpit`입니다. `docker compose down`도 DB 볼륨을 유지합니다. 데이터를 보존하려면 `down -v`를 사용하지 마세요. Mailpit에는 영구 볼륨을 설정하지 않았습니다.

## 정식 커리큘럼

확정된 v1.2 커리큘럼은 `curriculum/topics_v1.2_part1.json`~`topics_v1.2_part4.json`이다. 20개 대분류·400개 질문(파일당 100개)을 원본 그대로 보관한다. 앱 시작 시 자동 등록하지 않으며 [수동 Import 절차](docs/DEPLOYMENT.md#4-정식-커리큘럼-import)를 따른다. 기존 `topics.example.json`을 이미 Import했다면 첫 2개 UUID의 분류명이 달라 충돌하므로 먼저 기존 데이터를 확인한다.

## 핵심 동작

1. `CurriculumService.publish()`는 Topic과 같은 순서의 Letter 및 Revision 1을 만듭니다.
2. `ProgressService.nextLetter()`는 기존 미완료 Delivery를 먼저 확인하고, 이후 `SENT` 이력이 없는 가장 앞 ACTIVE Letter를 찾습니다.
3. `DeliveryService.prepareDueDelivery(userId, slot)`는 사용자 행을 잠그고 구독 상태·KST 발송 요일을 확인한 후 Delivery와 Revision을 고정합니다.
4. `LetterDispatchService`는 짧은 DB 트랜잭션으로 작업을 확보하고 잠금을 해제한 뒤 Provider를 호출합니다. 접수 성공은 `SENT`, 전달·Bounce·Complaint는 별도 결과로 추적합니다.
5. `LetterGenerationService`는 수집·작성·리뷰·규칙 검증을 거쳐 기존 공개 서비스를 호출합니다. 실패는 최대 총 4회 후 Topic을 보류하고, 대기 시각 이후 다음 호출로 복구합니다. 재시도는 Scheduler의 30초 복구 점검이 retry_at 이후 연결합니다.
6. 재시도는 고정된 Revision·요청 본문·멱등 키를 재사용합니다. 실패한 글은 건너뛰지 않으며 결과 불명 요청은 안전 기한 이후 발송을 보류합니다.

예: A·B 수신 후 A와 B 사이에 X를 삽입하면 X → C 순서로 진행합니다. ID나 마지막 순서 숫자가 아니라 **사용자별 SENT 기록**으로 판단하기 때문입니다.

## 문서

| 확인할 내용 | 문서 |
| --- | --- |
| 서비스 정책·커리큘럼·구현 상태 | [PRODUCT_SPEC](docs/PRODUCT_SPEC.md) |
| 구조·도메인·DB 제약·동시성·웹 UI | [ARCHITECTURE](docs/ARCHITECTURE.md) |
| 가입·Magic Link·세션·보안 | [AUTH](docs/AUTH.md) |
| 구독 API·요일·정지/재개 | [SUBSCRIPTION](docs/SUBSCRIPTION.md) |
| 모든 메일의 전송·재시도·Webhook·디자인 | [EMAIL_DELIVERY](docs/EMAIL_DELIVERY.md) |
| 자료 수집·LLM 생성·검증·공개 | [LETTER_GENERATION](docs/LETTER_GENERATION.md) |
| 예약·복구·가상 시간 테스트 | [SCHEDULER](docs/SCHEDULER.md) |
| CI·배포·import·백업/복원 | [DEPLOYMENT](docs/DEPLOYMENT.md) |
| 동의·개인정보·탈퇴·보존 | [PRIVACY](docs/PRIVACY.md) |
| 날짜별 테스트·실제 확인·미검증 범위 | [VERIFICATION](docs/VERIFICATION.md) |

개발 규칙은 [AGENTS.md](AGENTS.md)를 따릅니다. 새로운 작업 결과는 관련 계약 문서와 검증 기록에 반영하며 별도 단계별 보고서를 늘리지 않습니다.

## 정기 자동화와 가상 시간 테스트

기본은 모두 꺼져 있습니다. local은 Fake LLM + Mailpit으로만 실행하며 생성은 개발 표시 Topic, 발송은 개발 표시 테스트 계정으로 제한합니다.

```bash
# 개발 전용 전체 흐름: 임시 PostgreSQL + Mailpit + 고정 Clock
./gradlew test --tests 'dev.csletter.scheduler.AutomationMailpitIntegrationTest'
# 중복 슬롯·재시작·실패/Backoff·요일·차단 테스트
./gradlew test --tests 'dev.csletter.scheduler.SchedulerIntegrationTest'
```

가상 월요일 02:00 생성 → 08:00 발송 → 수요일 02:00 생성 → 08:00 발송을 실행하고, 같은 슬롯을 반복해도 메일은 2개인지 검사합니다. 실제 서버 시간·사용자 데이터는 바꾸지 않습니다. 테스트가 끝나면 임시 컨테이너는 제거됩니다.

지속적인 local 예약 실행은 `/dev/generation`의 Fixture를 먼저 준비한 다음 `/dev/email`에서 테스트 계정 구독을 준비하고, 아래 환경변수를 설정해 앱을 시작합니다. 기존 테스트 계정에 구독/진도가 있으면 Fixture가 덮어쓰지 않으므로 새 임시 DB가 필요한 경우 [SCHEDULER.md](docs/SCHEDULER.md)를 참조하세요.

```bash
export SCHEDULER_GENERATION_ENABLED=true
export SCHEDULER_DELIVERY_ENABLED=true
export SCHEDULER_RECOVERY_ENABLED=true
export SCHEDULER_RECOVERY_INTERVAL_MS=30000
./gradlew bootRun
```

실제 예약 시각에는 KST 월~금 02:00/08:00에만 새 슬롯을 시작합니다. 앱이 꺼져서 놓친 슬롯은 소급 시작하지 않습니다. 이미 시작한 슬롯/Delivery/생성 작업만 복구합니다. 세부 상태·운영 설정·HTTP 접근이 차단된 내부 Actuator 메트릭은 [SCHEDULER.md](docs/SCHEDULER.md)에 정리했습니다.

## 소규모 MVP 출시 준비

기존 M1~M6 도메인/자동화를 유지하며 prod Magic Link도 Resend로 연결했습니다. `/` 진입 화면, 개인정보/국외 이전 안내와 별도 구독 동의, `/account.html` 본인 탈퇴·개인정보 삭제를 제공합니다. 학습 이메일의 Reply-To도 설정할 수 있습니다. 사용자 화면과 메일은 공통 디자인을 적용했으며 관리자 시스템은 추가하지 않았습니다.

- 실제 OpenAI 호출은 `OPENAI_CALLS_ENABLED=false`가 기본입니다. 명시적으로 true일 때만 Writer/Reviewer 각각 1회로 일일 DB 한도(`OPENAI_DAILY_CALL_LIMIT`, 기본 20)를 사용합니다. KST 자정 초기화, 실패/Timeout 포함, 서버 재시작 후에도 유지합니다. Fake에는 영향이 없습니다.
- prod는 정확한 Traefik IP만 신뢰하고 모든 회원의 `/actuator/metrics*` 접근을 거부합니다. 인증은 이메일/IP 제한에 더해 전체 15분 30회 제한을 사용합니다.
- [배포·GHCR·커리큘럼 import·백업/복원](docs/DEPLOYMENT.md), [개인정보·동의·탈퇴](docs/PRIVACY.md), [실제 검증 범위](docs/VERIFICATION.md).
- 운영 설정 템플릿: `.env.production.example`. 실제 `.env.production`은 Git 제외입니다. 사용자만 값을 작성하고 홈서버의 모든 작업을 직접 실행합니다.
- Dockerfile/prod Compose와 GitHub-hosted Actions 구성을 추가했습니다. 실제 GHCR 게시·DNS/Traefik 적용·운영 발송·유료 OpenAI 호출·홈서버 배포는 수행하지 않았습니다.

처음 직접 사용하려면 기존 local/Mailpit 실행 후 `/`에서 가입 → 구독 → `/account.html` 탈퇴를 확인하세요. 개발 생성/발송 화면은 기존 지정 테스트 계정에만 열리며 Production에 노출되지 않습니다. prod는 운영자/실수신 연락처/Reply-To/신뢰할 Traefik IP/Resend 설정이 있어야 시작합니다.
