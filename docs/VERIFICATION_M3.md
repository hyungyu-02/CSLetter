# Milestone 3 검증 기록

검증일: 2026-10-10 KST. 현재 워크스페이스에서 직접 실행한 결과다.

## 빌드·자동화

Java 21, Docker Engine 환경에서 다음 명령을 실행했다. 테스트마다 전용 Testcontainers PostgreSQL 17을 사용하며 Compose DB·기존 홈서버에는 테스트용 TRUNCATE를 실행하지 않았다.

```bash
./gradlew clean build --no-daemon
```

최종 결과: **BUILD SUCCESSFUL**, 102개 통과, 실패·오류·건너뜀 0. 환경의 기본 Java가 17이므로 검증 셸에만 JDK 21 JAVA_HOME을 지정했다.

| 테스트 클래스 | 통과 |
|---|---:|
| DomainIntegrationTest — M1 실제 DB 회귀 | 36 |
| SubscriptionTest — 기존 도메인·KST 경계 | 7 |
| AuthIntegrationTest — M2 실제 DB·인증·HTTP 회귀 | 26 |
| SubscriptionApiIntegrationTest — M3 실제 DB·보안 필터·API | 33 |
| 합계 | **102** |

M3에서 확인한 계약:

- 5개 API의 비인증 401, 변경 요청 CSRF 누락 403.
- 신규 계정에 구독 없음 404, 생성 201·ACTIVE·요일 정렬·선택 저장, 최소 1일/최대 5일.
- 빈 목록·null·주말·중복·초과 개수·잘못된 enum/숫자/JSON·임의 userId/status 필드 거부 400.
- 중복 생성 409, 기존 PAUSED 상태·요일·행 ID 유지.
- 겹치는 요일을 포함한 전체 교체, 잘못된 입력의 원자적 롤백, PAUSED 중 요일 저장.
- 반복 pause/resume 및 실제 정지·재개 3회 반복, 같은 요일 저장의 멱등성.
- query/header의 타 사용자 ID 무시, 계정마다 본인 구독만 접근.
- 동시 생성 한 건 201/다른 건 409; Subscription 1개 및 중복 없는 Schedule.
- 동시 요일 교체의 완전한 목록 유지; 동시 동일 정지·재개 요청 모두 200.
- SENT·FAILED 이력의 모든 컬럼, 고정 Revision·다음 진도·선택 요일·슬롯 watermark 유지.
- 생성·실제 변경·재개 시 과거 및 현재 08:00 슬롯 제외.
- 실제 요일 변경은 준비된 PENDING 시작을 차단하고 다음 유효 슬롯에 같은 Delivery 재사용.
- 같은 요일 재저장은 PENDING 시작을 허용. 정지 후 이미 PROCESSING인 작업의 결과 기록 허용.
- 새 임시 DB에서 V1·V2 Flyway 적용 및 JPA validate 성공. 기존 DB에서 두 마이그레이션 검증 성공·버전 2 유지. M3 스키마 변경 없음.

보고서: `build/reports/tests/test/index.html`; 개수 근거: `build/test-results/test/TEST-*.xml`.

## 실제 앱·브라우저

Compose의 CSLetter 전용 PostgreSQL·Mailpit만 시작하고, 빌드한 JAR를 `local` 프로필 및 loopback `127.0.0.1:18080`에서 실행했다. AUTH_BASE_URL도 `http://localhost:18080`으로 맞췄다. 수동 확인용 이메일은 `m3-browser-check@example.com`이며 실제 외부 메일은 보내지 않았다.

1. 비로그인 설정 화면: 로그인 안내, 요일·시작 버튼 비활성.
2. 인증 화면 → Mailpit 링크 → 같은 브라우저 확인 POST → 세션 로그인 및 구독 설정 링크 표시.
3. 최초 화면의 미구독 상태 및 요일 미선택 오류 확인.
4. 월·수·금 선택 → 구독 시작 → ACTIVE와 체크 상태 확인.
5. 화·목으로 변경 → 저장 → 새로고침 후 두 요일만 선택된 상태 확인.
6. 일시정지 → PAUSED 및 요일 유지.
7. PAUSED 중 월·목으로 저장 → PAUSED 유지 → 재개 → ACTIVE·월/목 유지.
8. 인증 화면에서 로그아웃 → 설정 화면 재접근 시 로그인 안내·비활성 입력 확인.

실제 HTTP에서 `/actuator/health`는 200 `{"status":"UP"}`, 비로그인 `GET /api/me/subscription`은 401 `{"code":"UNAUTHENTICATED"}`를 반환했다. 잘못된 JSON·요일 입력은 위 PostgreSQL API 통합 테스트에서 400과 DB 보존을 검증했다.

화면 기록:

- [정지 상태와 요일 보존](images/m3-paused.png)
- [재개 완료](images/m3-active.png)
- [로그아웃 후 로그인 안내](images/m3-unauthenticated.png)

검증 후 앱·임시 브라우저 탭·이번에 시작한 Compose 컨테이너를 중지했다. DB 볼륨·기존 로컬 데이터는 보존했다. 브라우저 확인용 계정과 구독도 로컬 DB에 남아 있다.

## 범위

건너뛴 자동화 테스트 및 미해결 실패는 없다. 실제 Letter 메일, 외부 Provider, 스케줄러, LLM, 진도 UI, 탈퇴, 운영 배포는 이번 범위에 포함하지 않았다. 현재 화면은 설정 관리만 수행하며 실제 발송 작업을 만들지 않는다. 다음 단계는 Milestone 4의 Provider 연동·렌더링·접수/전달 결과 처리다.
