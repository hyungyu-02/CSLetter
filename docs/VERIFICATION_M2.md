# Milestone 2 검증 기록

검증일: **2026-10-09 (Asia/Seoul)**. 로컬 개발 환경과 격리된 테스트 DB에서 검증했다. 운영 배포·외부 이메일은 수행하지 않았다.

## 결과

| 항목 | 결과 |
|---|---|
| Java·빌드 | Temurin 21.0.9, Gradle Wrapper 8.14.6, `clean build --no-daemon` 성공 |
| 전체 테스트 | **69개 통과**, 실패·오류·건너뜀 0 |
| M1 회귀 | 기존 PostgreSQL 도메인 36개 + 순수 도메인 7개 통과 |
| M2 인증 | PostgreSQL 인증·HTTP·보안 26개 통과 |
| 새 DB | Testcontainers PostgreSQL 17에서 V1·V2 적용, JPA validate 성공 |
| 기존 로컬 DB | 기존 V1을 유지한 채 V2 적용, Flyway success 확인 |
| 패키지 앱 | 최종 JAR를 local 프로필로 localhost:18080에 실행 |
| Health·비인증 조회 | Health 200 UP, 비인증 `/api/me` 401 UNAUTHENTICATED |
| 실제 메일 | Spring Mail SMTP → loopback Mailpit 메일 수신 확인 |
| 실제 브라우저 | 요청 → 메일 링크 → 확인 POST → 로그인 성공 → 링크 재사용 거부 → 로그아웃 |
| 데이터 확인 | 로컬 검증용 인증 계정 1개, 소비된 토큰 1개, 구독 0개 |

## 주요 자동화 검증

- 인증 전 계정 미생성, 인증 후 신규 계정 생성, 기존/미인증 계정의 같은 ID 유지 및 인증 시점 기록.
- 중복 가입 요청, 서로 다른 링크의 동시 가입에도 사용자 한 명만 생성.
- 같은 토큰의 동시 소비에서 하나만 성공. 토큰 재사용·만료 정각·잘못된 토큰 거부.
- 원문 미저장·지문 저장, 다른 브라우저 바인딩 거부, GET 확인 시 미소비.
- 계정 생성 중 DB 실패 시 토큰 소비도 롤백.
- Spring Security 세션 ID 교체, 로그인 후 이전 CSRF 거부, 새 CSRF로 로그아웃, 세션 무효화.
- 실제 HTTP 클라이언트의 쿠키·CSRF·가입·로그인·me·로그아웃·이후 401 흐름.
- 신규/기존 계정의 같은 요청 응답, 클라이언트 userId로 다른 사용자 선택 불가.
- 이메일 정규화와 같은 제한 버킷, IP·이메일·검증·CSRF 조회 제한, 동시 제한 검사 상한, X-Forwarded-For 우회 거부, 윈도우 재개.
- 메일 실패 시 링크 폐기·계정 미생성. Host 헤더로 링크 주소 변조 불가.
- 기존 진도·중간 삽입·Revision·DB 제약·동시 발송 준비 및 시작 회귀.

## 실제 브라우저 증거

실제 Mailpit의 SMTP 메일을 읽고, 같은 브라우저에서 링크를 열어 로그인했다. 링크 원문은 기록·화면 캡처에서 제외했으며 확인 화면의 주소에는 fragment가 남지 않았다.

![Magic Link 로그인 성공](images/m2-login.png)

![로그아웃 성공](images/m2-logout.png)

## 발견한 문제와 수정

- Spring Security와 도메인에 같은 `User` 클래스명이 있어 와일드카드 import가 모호해졌다. 명시적인 import로 수정했다.
- 최초 전체 실행은 65개 중 한 테스트가 실패했다. POST 전용 인증 필터의 GET 요청은 404인데 테스트가 405를 기대했다. 실제 계약에 맞춰 404를 검증하고 토큰이 소비되지 않았음을 확인했다.
- 공식 6.5 API에서 deprecated 성공·실패 핸들러 이름을 현재 `successHandler`·`failureHandler`로 교체했다.

## 재실행과 경계

```bash
# JDK 21, Docker Engine이 필요한 전체 빌드·테스트
./gradlew clean build

# 실제 개발용 SMTP·브라우저 확인
docker compose up -d --wait postgres mailpit
set -a
source .env
set +a
./gradlew bootRun
```

`http://localhost:8080/auth/index.html` → `http://localhost:18025`의 메일 → 같은 브라우저에서 확인 → 로그아웃. 앱 포트를 변경하면 AUTH_BASE_URL도 바꾼다. 기존 `.env`는 덮어쓰지 않고 `.env.example`의 새 항목을 추가한다.

HTML 보고서: `build/reports/tests/test/index.html`. JUnit XML: `build/test-results/test/`. 검증 후 앱과 CSLetter PostgreSQL·Mailpit을 중지했으며 DB 볼륨은 보존했다.

실제 외부 Provider, Production HTTPS·프록시·다중 인스턴스, 30분의 실제 경과를 기다리는 장기 세션 검증은 수행하지 않았다. 30분 idle 만료는 Servlet 컨테이너 설정을 사용한다. 세션은 메모리 저장, 자동 인증 데이터 정리는 이후 운영 단계다. 건너뛴 자동화 테스트는 없다. 구독 API·요일 설정 흐름은 Milestone 3이다.
