# Magic Link 가입·로그인

## 흐름과 범위

가입과 로그인은 하나의 흐름이다. 이메일 요청 → 동일한 202 응답 → local Mailpit 또는 prod Resend 메일 → 사용자의 확인 POST → 새 계정 생성 또는 기존 계정 로그인 → 서버 세션으로 사용자 조회. 이메일을 입력하는 시점에는 계정·구독을 생성하지 않는다. 비밀번호·소셜 로그인·JWT는 구현하지 않는다. 로그인 후 구독 관리 흐름은 [SUBSCRIPTION.md](SUBSCRIPTION.md)를 따른다.

화면은 `/auth/index.html`, 확인 화면은 `/auth/confirm.html`이다. 모든 API는 같은 origin에서 사용하며 CORS를 별도로 허용하지 않는다.

## API 계약

| 메서드·경로 | 요청 | 결과 |
|---|---|---|
| `GET /api/auth/csrf` | 인증 불필요, 세션 쿠키 유지 | 200 `{headerName, parameterName, token}` |
| `POST /api/auth/magic-links` | form-urlencoded `email`, `privacyConsent=true`, `overseasConsent=true`, `ageConfirmed=true`, CSRF 헤더·세션 쿠키 | 202 `{code: MAGIC_LINK_REQUEST_ACCEPTED}` |
| `POST /api/auth/magic-links/verify` | form-urlencoded `token`, CSRF 헤더·요청한 세션 쿠키 | 200 `{code: AUTHENTICATED}`와 갱신된 세션 쿠키 |
| `GET /api/me` | 인증된 세션 쿠키 | 200 `{id, email, emailVerified}`; 비인증 401 |
| `POST /api/auth/logout` | 현재 CSRF 헤더·세션 쿠키 | 204, 세션 무효화·쿠키 삭제 |

CSRF 헤더 이름은 응답의 `headerName`을 사용한다. 로그인 시 이전 CSRF 토큰이 폐기되므로 로그인 이후 변경 요청·로그아웃 전에는 CSRF를 다시 조회한다. GET 로그아웃·GET 토큰 검증은 제공하지 않는다.

에러는 고정된 `code`만 반환하고 토큰·DB 예외·계정 존재 여부를 넣지 않는다.

| 상황 | HTTP·code |
|---|---|
| 잘못된 이메일 형식 | 400 `INVALID_EMAIL` |
| 잘못됨·만료됨·이미 사용됨·다른 브라우저의 링크 | 401 `INVALID_MAGIC_LINK` |
| 비인증 접근 | 401 `UNAUTHENTICATED` |
| CSRF 누락·불일치 | 403 `FORBIDDEN` |
| 요청 제한 | 429 `AUTH_RATE_LIMITED`, `Retry-After: 900` |
| 메일 전송 불가 | 503 `AUTH_MAIL_UNAVAILABLE`, 해당 토큰 폐기 |

신규·기존 계정 모두 동일한 코드·메일 흐름을 사용한다. 요청 경로에서 계정 존재 여부를 조회하지 않으며 잘못된 이메일 형식은 계정 여부와 독립적으로 거부한다.

## 토큰과 브라우저 바인딩

- SecureRandom 32바이트(256비트)를 URL-safe Base64로 생성한다. 원문은 메일을 전달할 때만 사용하며 DB에는 SHA-256 지문만 저장한다.
- 기본 만료는 10분, `csletter.auth.token-ttl`로 설정한다. 만료 시각 **정각부터** 사용할 수 없다. 설정 상한은 30분이다.
- 브라우저 세션에 별도의 32바이트 난수를 저장하고 토큰에는 그 지문을 묶는다. 다른 브라우저·로그아웃된 세션에서는 링크를 소비할 수 없다.
- 확인 링크는 `AUTH_BASE_URL/auth/confirm.html#token=...`이다. fragment는 HTTP 요청에 포함되지 않으며 화면 JS는 읽은 뒤 URL에서 즉시 지운다. 토큰을 query string·로그·API 응답에 출력하지 않는다.
- 링크를 여는 것만으로 로그인하지 않는다. 사용자가 확인 버튼을 누르는 CSRF 보호 POST에서만 소비한다. 메일 스캐너의 GET 접근이 링크를 소모하지 않는다.
- 새 요청은 기존 유효 링크를 폐기하지 않는다. 각 링크는 한 번만 사용할 수 있으며 동시 소비·중복 가입에도 계정은 하나다.
- 소비와 계정 upsert는 같은 DB 트랜잭션이다. 계정 저장이 실패하면 토큰도 사용되지 않은 상태로 롤백된다.

바인딩은 공격자의 계정으로 피해자 브라우저를 로그인시키는 login CSRF를 막기 위한 선택이다. 대신 같은 브라우저·같은 호스트에서 링크를 열어야 한다. 다른 기기에서는 해당 기기에서 다시 요청한다.

## 세션과 요청 제한

Spring Security의 [OTT 로그인](https://docs.spring.io/spring-security/reference/servlet/authentication/onetimetoken.html)을 사용하고, 지문 저장을 위한 OneTimeTokenService만 교체했다. 세션 ID 교체·SecurityContext 저장·로그아웃·[CSRF 보호](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html)는 프레임워크에 맡긴다.

- 쿠키: `CSLETTER_SESSION`, HttpOnly, SameSite=Lax, cookie 전용 세션 추적. 기본/prod는 Secure, local HTTP만 Secure=false다.
- 세션은 메모리 저장, 30분 **미사용** 시 만료한다. 앱 재시작 후에는 로그인해야 한다. 절대 수명·DB 세션 저장·전체 기기 로그아웃은 아직 추가하지 않았다.
- `/api/me`는 UserPrincipal의 UUID를 조회한다. 클라이언트가 보낸 userId나 X-User-Id로 계정을 선택하지 않는다.
- 기본 응답은 no-store이며 CSP·frame 차단·no-referrer·nosniff를 사용한다.

15분 고정 윈도우 제한:

| 대상 | 상한 |
|---|---|
| 링크 요청 / 정규화 이메일 | 3회 |
| 링크 요청 / 직접 연결 IP | 10회 |
| 링크 검증 / 직접 연결 IP | 20회 |
| CSRF 조회 / 직접 연결 IP | 60회 |

카운터는 PostgreSQL upsert와 독립 트랜잭션으로 기록한다. 여러 요청이 동시에 검사해도 상한을 넘지 않으며 인증 실패로 카운터가 롤백되지 않는다. 이메일·IP 대신 scope와 대상의 SHA-256 지문을 키로 저장한다.

공통/local은 전달 헤더를 신뢰하지 않는다. prod는 Tomcat native RemoteIpValve에 정확히 지정한 Traefik IP만 신뢰하고 그 외 연결의 X-Forwarded-For/Proto를 무시한다. 신뢰한 프록시가 전달한 체인도 오른쪽부터 검증한다. DEPLOYMENT.md 참고. 전체 인증 메일 요청 상한은 15분 30회다.

## 메일 교체와 운영 경계

`AuthMailSender`는 인증 이메일 전달만 담당한다. `LocalAuthMailSender`는 `local & !prod`에서 Spring Mail → loopback Mailpit으로 보내며 nonlocal Resend는 `ResendAuthMailSender`가 기존 Adapter를 재사용하고 provider disabled이면 `DisabledAuthMailSender`가 발송을 거부한다. Provider를 교체해도 토큰 생성·소비·계정·세션 정책은 유지한다.

메일 주소와 링크는 Mailpit에서만 확인한다. [Mailpit 공식 Docker 구성](https://mailpit.axllent.org/docs/install/docker/)을 사용하며 SMTP 11025·UI 18025를 loopback에 노출한다. Host allowlist를 설정하고 외부 발송·영구 볼륨·운영 연결을 구성하지 않았다.

`AUTH_BASE_URL`은 신뢰할 설정값을 사용하며 요청 Host 헤더에서 링크를 만들지 않는다. prod에서는 HTTPS base URL과 Secure 쿠키가 필요하다. prod는 Resend 설정이 필요하며 local은 Mailpit을 사용한다.

만료 토큰·오래된 요청 제한은 MVP의 매시간 개인정보 정리에서 삭제한다. 만료·소비 여부는 정리 시각과 무관하게 즉시 강제한다. 인증 메일의 prod Resend 연결은 구현했으며 실제 발송 검증은 사용자 준비 후 별도로 한다.

## Milestone 4와의 연결

Letter 학습 메일은 별도 Provider 경계로 구현하며 인증용 Mailpit 흐름·세션·일반 API CSRF는 유지한다. 이메일 하단의 서명 링크로 본인 구독을 PAUSED 처리할 수 있지만 계정·요일·Delivery는 보존한다. Hard Bounce·Complaint·Suppressed의 차단은 일반 resume으로 해제하지 않는다. 세부 계약은 [EMAIL_DELIVERY.md](EMAIL_DELIVERY.md)를 따른다.

## MVP 계약 추가

Magic Link 요청 form에 privacyConsent/overseasConsent/ageConfirmed=true가 필요하다. 누락은 400 CONSENT_REQUIRED다. 동의 버전 없는 이전 토큰은 재요청한다. prod는 ResendAuthMailSender로 기존 Resend Adapter를 사용하고 토큰 실패를 폐기한다. 인증 발송은 학습 Delivery에 기록하지 않는다. 전체 15분 30회 제한을 추가했고 신뢰한 Traefik IP만 요청 제한에 반영한다. 설정/탈퇴/보존은 [PRIVACY.md](PRIVACY.md), [DEPLOYMENT.md](DEPLOYMENT.md)를 따른다.

## 사용자 화면 개선 (2026-11-05)

가입·로그인 및 확인 화면에 공통 내비게이션·카드·진행/오류 상태를 적용했다. 필수 동의 입력과 요청·확인 POST 계약은 유지한다. 로그인 확인 후 요청 폼을 숨기고 구독 설정을 안내하며, 확인 링크가 없으면 확인 버튼을 비활성화한다. 화면 구조는 [ARCHITECTURE.md](ARCHITECTURE.md), 실제 API와 가짜 API 검증의 구분은 [VERIFICATION.md](VERIFICATION.md)를 따른다.

## 이메일 디자인 통일 (2026-11-06)

로그인 메일은 `AuthEmailRenderer`와 `email/login.html`을 사용하고 뉴스레터와 `email/layout.html`의 헤더·카드·푸터를 공유한다. Resend에는 기존 text와 함께 html을 전달하며, local Mailpit도 UTF-8 HTML/텍스트 대체 본문을 포함한 MIME 메일을 보낸다. HTML 버튼과 복사용 주소 모두 기존 fragment 링크를 HTML escape하여 삽입한다. 브라우저 바인딩·확인 POST·토큰 소비·만료·실패 시 revoke 정책은 변경하지 않는다. 메일 원문과 링크를 로그에 추가하지 않는다. 메일 디자인 계약은 [EMAIL_DELIVERY.md](EMAIL_DELIVERY.md), 검증·클라이언트 호환성 범위는 [VERIFICATION.md](VERIFICATION.md)를 따른다.
