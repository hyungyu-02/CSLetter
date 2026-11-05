# 개발 로드맵

| 단계 | 범위 | 확인할 완료 조건 |
|---|---|---|
| 1. 프로젝트·핵심 도메인 | Java 21 프로젝트, Flyway, 7개 엔티티, 개인 진도·발송 준비, 테스트·문서 | 빌드·PostgreSQL 마이그레이션·Health·중간 삽입·DB 중복·동시성 검증 |
| 2. 가입·이메일 인증 | Magic Link 가입·로그인, 안전한 일회성 토큰, 세션·로그아웃·me, 요청 제한, 로컬 메일 | 중복 가입·토큰 소비·만료·세션·CSRF·요청 제한·SMTP 흐름 검증 |
| 3. 구독 관리 | 상태·요일 API와 사용자 설정 흐름 | 월~금 1~5일, 정지·재개·설정 적용 경계 |
| 4. 실제 Delivery | 이메일 Provider, 렌더링, 접수 결과·전달 이벤트 | idempotency·조회·bounce·수신 거부·Revision 추적 |
| 5. LLM 생성·검증 | 자료 검색 → 작성 → 리뷰 → 규칙 검증 | 재생성 상한, 실패 보류, 다음 Topic 처리, 독립 콘텐츠 |
| 6. 예약·자동 재시도 | KST 02:00 생성·08:00 발송, 실패 재시도, PROCESSING 복구 | 동일 슬롯 재실행 안전성, 시간순 처리, 콘텐츠 부족 보류 |
| 7. 홈서버 배포·운영 | Secret 주입, 배포·복구, 메트릭·알림 | 기존 서비스 영향 없는 배포, DB 백업·복원·운영 증거 |

1~6단계를 구현했다. 4단계는 Resend adapter·Mailpit Letter 렌더링·접수/전달 상태·재시도·Webhook·안전한 구독 정지를 제공한다. 실제 Resend 호출·도메인 인증·운영 배포는 수행하지 않았다. 5단계는 실제 문서 수집·OpenAI adapter·Fake 생성·Reviewer/Rule·작업 이력·Backoff·보류/복구·안전한 공개를 제공한다. 실제 유료 OpenAI 호출은 수행하지 않았다. 6단계는 평일 KST 02:00 생성·08:00 발송·30초 복구, 중복 슬롯 방지와 부분 작업 복구를 제공한다. 실제 Production 배포는 수행하지 않았다.

검증 기록: [M1](VERIFICATION.md), [M2](VERIFICATION_M2.md), [M3](VERIFICATION_M3.md), [M4](VERIFICATION_M4.md), [M5](VERIFICATION_M5.md), [M6](VERIFICATION_M6.md).

## 다음 단계

- **M5 완료:** 실제 Source Retrieval → Writer → Reviewer → Rule, 최초 1회 + 재생성 3회. 공개·발송을 분리했다. 실제 모델의 품질·비용은 유료 opt-in 테스트 실행 전이다.
- **M6 완료:** 날짜별 슬롯과 대상 snapshot, 기본 비활성화 설정, 고정 Clock + 임시 PostgreSQL/Mailpit 전체 자동화 Harness. 놓친 슬롯을 새로 만들지 않으며 시작된 작업만 복구한다. Source·실제 콘텐츠 부족과 REVIEW는 안전하게 보류한다.
- **현재:** MVP의 코드·배포 파일은 아래와 같이 보강했다. 사용자만 계정/문의/도메인/HTTPS/Secret·홈서버를 준비하고 제한된 실제 연동을 검증한 뒤 자동화를 활성화한다.
- **운영 전:** Resend/OpenAI 계정·도메인/DKIM·Webhook/실제 모델·실수신 문의, 처리방침과 실제 계약/보존 일치, 백업/복원과 결과 불명 REVIEW 대응을 확인한다. 지속 세션/관리자 UI는 초기 필수가 아니다.

이후 기능이나 기존 홈서버 운영 변경을 임의로 수행하지 않는다.

## MVP 구현 보강 완료 (운영 적용 전)

M7을 추가로 세분화하지 않고 소규모 운영에 필요한 코드·문서를 보강했다. Resend 인증/Reply-To, 최소 동의·처리방침·탈퇴, DB 일일 OpenAI 한도와 전체 호출 중지, 정확한 프록시 신뢰/HTTP 메트릭 차단, Docker/prod Compose/테스트 후 GHCR 게시 Workflow, 소량 공식 Topic/Source import, 백업/복원 가이드를 추가했다.

로컬 전체 테스트 376개 통과. 실제 OpenAI/Resend·홈서버·DNS/Traefik·GitHub 게시는 미실행이다. 사용자는 DEPLOYMENT.md에 따라 계정/Secret/문의·도메인 준비 → GHCR 빌드 확인 → 서버 전용 구성 → 본인 소규모 실제 검증 → 자동화 활성화 → 외부 공개 순서로 진행한다. 관리자 기능·새 인프라·운영 자동 배포는 만들지 않는다.
