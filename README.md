# CSLetter

[![Build and publish](https://github.com/hyungyu-02/CSLetter/actions/workflows/build.yml/badge.svg)](https://github.com/hyungyu-02/CSLetter/actions/workflows/build.yml)

**평일 아침 8시, CS 면접 질문 하나와 해설을 메일로 보내 주는 학습 서비스입니다.**

👉 [csletter.hyungyu.dev](https://csletter.hyungyu.dev)

- 평일 중 최대 3일을 고르면, 그 요일 아침 8시(KST)에 질문 하나와 해설을 메일로 받습니다.
- 운영체제, 네트워크, DB, Java, Spring, 분산 시스템까지 **402개 주제**를 정해진 순서대로 받습니다.
- 해설은 AI가 **공식 문서를 근거로** 쓰고, 다른 AI 검수와 규칙 검사를 통과한 글만 발송합니다.
- 가입과 로그인에 비밀번호가 없습니다. 메일로 받은 링크로 로그인합니다.

## 주요 기능

| 기능 | 설명 |
|---|---|
| 메일 링크 로그인 | 10분 동안 한 번만 쓸 수 있는 링크를 보냅니다. 링크를 연 기기에서 로그인됩니다. |
| 구독 관리 | 받을 요일을 최대 3일까지 고르고, 일시정지·재개할 수 있습니다. 메일 하단의 링크로 바로 일시정지할 수도 있습니다. |
| 순차 학습 | 사람마다 받은 위치를 기억합니다. 실패한 회차를 건너뛰지 않고 다음 날 다시 보냅니다. |
| 지난 레터 | 받은 레터를 웹에서 분야별로 다시 읽을 수 있습니다. 글을 고치면 이미 받은 레터도 최신 글로 보입니다. |
| 탈퇴 | 계정, 구독, 발송 기록을 즉시 삭제합니다. |
| 관리자 화면 | 통계, 회원, 레터, 발송, 예약 작업을 조회·관리하고 운영 설정을 바꿉니다. |

## 시스템 구성

```mermaid
flowchart LR
    subgraph Home["홈서버 (Docker Compose)"]
        Traefik["Traefik<br/>HTTPS"] --> App["Spring Boot 앱<br/>(스케줄러 내장)"]
        App --> DB[("PostgreSQL 17")]
        Prom["Prometheus · Grafana<br/>Loki"] -. "관리 포트 8081" .-> App
    end
    User["사용자 브라우저"] --> Traefik
    App -- "02:00 레터 생성" --> OpenAI["OpenAI<br/>Responses API"]
    App -- "08:00 발송" --> Resend["Resend"]
    Resend -- "전달 결과 웹훅" --> Traefik
    GHA["GitHub Actions"] -- "테스트 통과한 이미지" --> GHCR["GHCR"] -.-> App
```

**레터 생성 (월~토 02:00 KST, 미리 생성)**

1. **조사:** 면접에서 빠지면 안 되는 포인트를 먼저 정하고, 웹 검색으로 허용된 69개 도메인(공식 문서·표준·OS 매뉴얼, 대학 강의·교재, 원저자 논문·글) 안에서 근거를 찾습니다. 목록과 선정 기준은 `SourcePolicy`에 있습니다. 정책에 맞지 않는 인용은 빼고, 쓸 수 있는 인용 출처가 없으면 다음 단계로 넘어가지 않습니다.
2. **작성:** 조사 결과를 바탕으로 정해진 구성(핵심 답변, 동작 원리, 실무 적용, 꼬리 질문)의 글을 씁니다.
3. **AI 검수:** 별도 호출로 사실 오류, 출처와의 모순, 근거 부족, 잘못된 예제, 빠진 필수 포인트를 판정합니다.
4. **규칙 검사:** 수집한 URL만 인용했는지, HTML·외부 이미지가 없는지, 코드 블록이 닫혔는지, 분량·소제목·꼬리 질문 수가 맞는지 등을 코드로 확인합니다.
5. 실패하면 1분, 5분, 30분 뒤 다시 시도합니다. 4번 모두 실패하면 하루 보류하고, 하루 API 호출 상한 안에서만 다시 시도합니다.

**레터 발송 (평일 08:00 KST)**

1. 그날 받을 회원 목록을 한 번 저장합니다. 같은 날짜의 발송 작업은 하나만 만들어집니다.
2. 회원마다 다음 레터를 고르고, 메일 본문을 DB에 고정한 뒤 Resend에 보냅니다.
3. 실패하면 응답을 보고 다시 보낼지 판단합니다. 다시 보낼 때는 같은 본문과 같은 멱등 키를 쓰므로 메일이 두 번 가지 않습니다.
4. 전달·반송·스팸 신고 결과는 Resend 웹훅으로 받습니다. 반송이나 스팸 신고가 오면 구독을 자동으로 멈춥니다.

## 설계에서 신경 쓴 점

**같은 메일을 두 번 보내지 않기**
- DB 제약으로 막습니다. 한 회원은 같은 레터를 한 번, 같은 시각에 한 통만 받습니다(`UNIQUE(user_id, letter_id)`, `UNIQUE(user_id, scheduled_at)`).
- 처음 만든 메일 본문을 저장해 두고, 재시도에도 그 본문과 `Idempotency-Key`를 그대로 씁니다.
- 응답을 못 받은 요청(타임아웃 등)은 실패로 단정하지 않습니다. `UNKNOWN`으로 두고 멱등 키에 기대어 다시 보냅니다. 당일 재시도(최대 5번, 약 2시간 40분)로도 해결되지 않으면 운영자에게 알리고, 다음 발송일에 같은 레터를 다시 보냅니다. 이때 멱등 키가 만료됐으면 새 키를 쓰므로, 결과를 모른 채 끝난 요청은 드물게 두 번 갈 수 있습니다.

**외부 API를 DB 트랜잭션 안에서 부르지 않기**
- 발송은 "발송권 확보 → (트랜잭션 밖에서) Resend 호출 → 결과 기록"의 세 단계로 나눴습니다.
- 작업 중 앱이 죽으면 리스가 만료된 뒤 30초 주기 복구 작업이 이어받습니다.

**동시 요청 처리**
- 로그인 토큰은 해시만 저장합니다. `UPDATE ... WHERE consumed_at IS NULL AND expires_at > now RETURNING` 한 문장으로 소비해 두 번 쓰이지 않게 했습니다.
- 같은 이메일로 동시에 로그인해도 계정은 하나만 만들어집니다(PostgreSQL advisory lock과 upsert).
- 하루 LLM 호출 상한은 시도를 시작할 때 필요한 만큼 조건부 `UPDATE`로 예약하고, 쓰지 않은 만큼 돌려줍니다.

**AI가 쓴 글을 믿을 수 있게**
- 작성하는 호출과 검수하는 호출을 나눴습니다. 검수 결과는 JSON Schema로 받아 코드가 판정합니다.
- 프롬프트는 버전별 파일로 관리합니다(`src/main/resources/generation/prompts/`). 발행된 레터 20편을 검토해 찾은 문제(긴 분량, 들쭉날쭉한 구성, 반복되는 단서 문장)를 v3 프롬프트에 반영했습니다.
- 생성 시도마다 조사 요약, 초안, 검수 결과, 토큰 사용량을 DB에 남겨 실패 원인을 추적할 수 있습니다.

**개인정보**
- 로그와 모니터링 지표에 이메일 주소나 사용자 ID를 남기지 않습니다.
- 30일이 지난 발송 본문은 비웁니다. 탈퇴하면 반송·스팸 신고 차단용 해시(90일)만 남기고 모두 지웁니다.

**운영과 모니터링**
- 지표는 공개 포트가 아닌 별도 관리 포트(8081)로만 내보냅니다.
- 구독자 수, 남은 레터 수, 생성이 막힌 주제, LLM 호출·토큰, 발송 결과를 Grafana에서 봅니다. 구성은 [`ops/monitoring`](ops/monitoring/README.md)에 있습니다.

**관리자 화면 (`/admin`)**
- `ADMIN_EMAILS`에 적은 주소로 메일 링크 로그인을 하면 관리자입니다. 별도 비밀번호는 없습니다. 권한은 요청마다 확인하고, 로그인 후 12시간이 지나면 다시 로그인해야 합니다.
- 발송·생성·LLM 호출을 바로 일시정지할 수 있습니다. 환경변수로 꺼 둔 기능은 화면에서 켤 수 없습니다.
- 08:00이나 02:00 작업을 시작하지 못한 날에는 같은 날 안에 직접 시작할 수 있습니다.
- 학습 진도를 멈추게 하는 조작(공개된 레터 앞에 빈 주제 넣기, 발송이 남은 레터 내리기)은 거절합니다.
- 모든 조작은 회원 이메일 없이 기록하고 1년 뒤 지웁니다.

## 기술 스택

| 분류 | 사용 기술 |
|---|---|
| Backend | Java 21, Spring Boot 3.5, Spring Security (One-Time Token Login), Spring Data JPA, JdbcTemplate |
| Database | PostgreSQL 17, Flyway |
| AI | OpenAI Responses API (web search 도구, Structured Outputs) |
| Email | Resend (발송, 웹훅), Mailpit (로컬) |
| Frontend | 정적 HTML, CSS, JavaScript (프레임워크 없음) |
| Infra | Docker Compose, Traefik, GitHub Actions, GHCR |
| Monitoring | Micrometer, Prometheus, Grafana, Loki |
| Test | JUnit 5, Testcontainers, Mailpit |

## 프로젝트 구조

```text
src/main/java/dev/csletter
├── auth          메일 링크 로그인, 레이트리밋, 보안 설정
├── subscription  구독, 요일, 일시정지·재개
├── delivery      진도 계산, 발송 상태와 재시도
├── email         Resend·Mailpit 연동, 메일 렌더링, 웹훅, 구독 해지 링크
├── generation    AI 조사·작성·검수 파이프라인, 호출 예산
├── scheduler     02:00 생성, 08:00 발송, 복구 작업
├── curriculum    주제·레터 모델, 커리큘럼 가져오기
├── archive       지난 레터 조회
├── admin         관리자 화면 API, 권한, 조작 기록
├── settings      재배포 없이 바꾸는 운영 설정
├── monitoring    서비스 지표
└── user          회원, 탈퇴
src/main/resources/db/migration   Flyway 스키마 (V1~V10)
curriculum/                       주제 402개와 출처 점검 보고서
ops/monitoring/                   Prometheus·Grafana 설정
```

## 로컬 실행

JDK 21과 Docker가 필요합니다. 로컬에서는 가짜 LLM과 Mailpit을 쓰므로 API 키 없이 실행됩니다.

```bash
test -f .env || cp .env.example .env
docker compose up -d --wait postgres mailpit

set -a
source .env
set +a
./gradlew bootRun
```

- 앱: <http://localhost:8080>
- 받은 메일 확인(Mailpit): <http://localhost:18025>

## 테스트

Docker가 실행 중이어야 합니다. 통합 테스트는 Testcontainers로 임시 PostgreSQL과 Mailpit을 띄웁니다.

```bash
./gradlew clean build
```

- 로그인, 구독, 스케줄러, 발송 재시도, 웹훅, 생성 파이프라인, 탈퇴를 실제 DB와 함께 검증합니다.
- 실제 OpenAI를 호출하는 테스트는 비용이 들어 기본 실행에서 빠져 있습니다. 필요할 때만 따로 실행합니다.

```bash
CSLETTER_RUN_LIVE_LLM=true ./gradlew liveLlmTest
```

## 배포

1. `main`에 머지되면 GitHub Actions가 전체 테스트를 돌립니다.
2. 테스트를 통과한 JAR로 amd64, arm64 이미지를 만들어 GHCR에 `sha-<커밋>` 태그로 올립니다.
3. 홈서버에서 그 이미지를 받아 `compose.prod.yaml`로 실행합니다. 서버 반영은 수동입니다.

운영 설정 항목은 [`.env.production.example`](.env.production.example)에 있습니다.

## 제한점

- 스케줄러가 앱 안에서 돌기 때문에, 08:00부터 30분 안에 앱이 다시 뜨지 않으면 그날 발송 작업이 자동으로 시작되지 않습니다(그 안에 뜨면 복구 주기가 따라잡습니다). 이때는 관리자 화면에서 같은 날 안에 직접 시작합니다. 02:00 생성도 같습니다.
- 주제를 정해진 순서로만 보냅니다. 앞 주제의 생성이 계속 실패하면 그 뒤 레터도 발송이 멈춥니다.
- 시간대는 한국 시간(KST) 하나만 지원합니다.
- 발송은 한 프로세스가 0.6초 간격으로 순서대로 처리합니다(1,000명에 약 10분). 구독자가 크게 늘면 큐 기반 처리가 필요합니다.
