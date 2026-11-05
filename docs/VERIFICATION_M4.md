# Milestone 4 검증 기록

검증일: **2026-10-11 KST**. 현재 워크스페이스에서 직접 실행한 결과다.

## 빌드·자동화 테스트

JDK 21과 Docker Engine에서 `./gradlew clean build --console=plain`을 실행했다. 기본 Java 17 대신 검증 셸의 JAVA_HOME만 21로 지정했다. Testcontainers의 전용 PostgreSQL 17을 사용했으며 기존 Compose DB에 테스트용 TRUNCATE를 실행하지 않았다. 외부 Resend는 호출하지 않았다.

최종 **BUILD SUCCESSFUL**, **156개 통과**, 실패·오류·건너뜀 0. 기존 M1~3의 102개와 M4의 54개다.

| 테스트 클래스 | 통과 |
|---|---:|
| DomainIntegrationTest | 36 |
| AuthIntegrationTest | 26 |
| SubscriptionApiIntegrationTest | 33 |
| SubscriptionTest | 7 |
| EmailDeliveryIntegrationTest | 35 |
| ResendMailProviderTest | 16 |
| EmailRenderingSecurityTest | 3 |
| 합계 | **156** |

결과 근거: `build/reports/tests/test/index.html`, `build/test-results/test/TEST-*.xml`. 이번 실행 로그는 `/private/tmp/csletter-m4-final-build.log`다.

주요 검증:

- ACTIVE의 가장 앞 미수신 Letter·고정 Revision·SENT에서만 진도 진행. PAUSED·미구독·미인증은 Provider 호출 없음.
- HTML/Plain Text·제목·코드·표·꼬리 질문·학습 URL·구독 링크와 위험 HTML/URL 제거.
- 접수 Message ID 저장, 수정 후에도 같은 요청 지문/멱등 키/Revision으로 재시도, DB Delivery 1개 유지.
- 두 작업자의 동시 요청 중 하나만 HTTP 호출. HTTP가 대기하는 동안 구독 정지 트랜잭션이 완료됨.
- Backoff·5회 상한·영구 실패·429 공통 대기. 메시지 조회도 공통 제한을 지키며 조회의 429가 다른 사용자 발송을 대기시킴.
- Timeout·서버 중단 5분 소유권 복구·23시간 초과 보류·SMTP 결과 불명·Provider 변경 보류.
- 유효한 Svix Delivered, 변조/잘못된/오래된 서명 거부, 중복 1행, 역순 이벤트, API 응답 전 이벤트 연결.
- Hard Bounce·Complaint의 PAUSED·기록 보존·resume 후에도 발송 차단. Soft Bounce는 DELAYED 후 Delivered 가능.
- 정지 토큰 변조·만료·타 Delivery 권한 방지, GET no-op, 일반 POST CSRF, 표준 one-click 정확한 폼/서명.
- 알려진 Message ID 조회 시 재발송 없음, 개발 Fixture 소유권·기존 데이터 보호·일반 계정 거부·prod 개발 bean 제외.
- 실제 loopback HTTP 서버로 Resend 요청 계약·오류·Retry-After·75ms Timeout·조회·interrupt 처리 확인.

추가 스크립트는 `node --check` 문법 검사를 통과했다. 초기 검증의 CSRF 예외 경로 매칭 오류는 Spring Security 표준 PathPatternRequestMatcher로 수정했고 최종 회귀 테스트가 통과했다.

## Flyway·실제 앱

- 임시 PostgreSQL에서 V1~V3 신규 적용, SQL/JPA validate·기존 UNIQUE 제약과 동시성 테스트 성공.
- CSLetter 전용 Compose DB에서 기존 V1·V2를 유지하며 V3 적용 성공. 재기동 때 3개 migration validate·schema version 3·추가 적용 없음 확인.
- 최종 156개 테스트를 통과한 JAR를 local·loopback `127.0.0.1:18080`으로 기동했다. `/actuator/health`는 200 `{"status":"UP"}`다.
- `.local/email-link.key`는 `-rw-------` 권한이며 Git 제외 대상이다. Key 원문은 출력하지 않았다.

## 실제 브라우저·Mailpit

`csletter-demo@example.com`을 신규 개발 계정으로 사용했다. 앱 링크는 `http://localhost:18080`, Mailpit은 `http://localhost:18025`다.

1. 기존 인증 화면 → Mailpit Magic Link → 같은 브라우저 확인 POST → 로그인 성공.
2. 개발 화면에서 명시적 Fixture 생성, 월/수 ACTIVE·예시 커리큘럼 두 글 생성. 기존 M3 계정/구독은 보존.
3. 첫 글의 SMTP 접수 SENT와 실제 Message-ID 저장. Mailpit HTML·Text·휴대폰 보기에서 브랜딩·설명·표·코드·자료·구독 링크 확인.
4. 정지 링크 GET 후에도 ACTIVE 유지. 확인 POST 후 PAUSED, 월/수 및 SENT 기록 보존.
5. 최종 렌더링 개선 후 재기동·재로그인. PAUSED의 수동 발송 차단 확인.
6. 기존 구독 화면으로 재개하고 다음 글만 발송. 두 글 모두 SENT·attempt_count 1·서로 다른 SMTP Message-ID 확인.
7. 첫 SENT Delivery 재시도 요청에도 상태/시도 수/Message-ID 유지, 추가 Letter 메일 없음.
8. 재기동 전 받은 정지 링크를 다시 사용해 PAUSED 처리 성공. 선택 요일 두 개와 SENT 두 건 보존.

화면 기록:

- [Mailpit HTML 휴대폰 보기](images/m4-mailpit-html.png)
- [코드·꼬리 질문·하단 링크](images/m4-mailpit-detail.png)
- [개발용 발송 상태](images/m4-dispatch-status.png)
- [구독 정지·요일 보존](images/m4-unsubscribe.png)

검증 후 앱·임시 브라우저 탭·이번에 시작한 CSLetter Compose 컨테이너를 중지했다. DB 볼륨·기존 데이터·테스트 이력은 보존했다. 테스트 계정은 PAUSED이며 예시 두 Letter 모두 SENT 상태다. Fixture는 이력을 초기화하지 않으므로 반복 발송을 원하면 EMAIL_DELIVERY 문서의 별도 로컬 DB 방법을 사용한다. Mailpit은 영구 저장을 설정하지 않아 재기동 후 기존 메일이 남는다고 가정하지 않는다.

## 검증 경계

건너뛴 자동화 테스트와 미해결 실패는 없다. Resend 실제 계정·API·DNS/DKIM·외부 Webhook 전달·Gmail/Naver 실제 화면은 연결 전이므로 미검증이다. SMTP 접수 확인을 외부 수신함 전달로 보고하지 않았다. 정기 스케줄러·LLM·운영 배포·탈퇴·차단 해제 UI는 구현하지 않았다.
