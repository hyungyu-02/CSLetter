# MVP 개인정보·탈퇴 계약

작은 서비스에서 실제 처리하는 정보만 안내한다. 공개 페이지 `/privacy.html`과 이메일 인증 화면에서 수집·이용 동의, **별도 국외 이전 동의**, 만 14세 이상 확인을 받는다. 생년월일·신분증·선택적 광고 수신 동의는 수집하지 않는다. 이 MVP는 14세 미만 가입을 제공하지 않는다.

## 최소 동의·저장

- `POST /api/auth/magic-links`: 기존 form email에 `privacyConsent=true`, `overseasConsent=true`, `ageConfirmed=true`가 추가됐다. CSRF는 그대로다. 누락 시 `400 CONSENT_REQUIRED`, 토큰/메일을 만들지 않는다.
- V6가 auth_tokens/users에 정책 버전을, users에 동의 시각을 추가한다. 공개 흐름에서 세 확인을 거친 토큰만 해당 버전을 가진다. 계정은 소비 성공 시 생성하며 동의를 기록한다. 기존 V5 토큰·계정에 소급 동의를 부여하지 않는다. 버전 없는 이전 토큰은 재요청해야 한다.
- `POST /api/me/subscription`: 기존 weekdays에 `consent:true`가 필수다. 동의 버전·시각을 subscriptions에 같은 트랜잭션으로 기록한다. 기존 구독의 상태·진도·요일은 마이그레이션으로 바꾸지 않는다. 요일 변경·정지·재개에는 추가 동의를 요구하지 않는다.
- 서비스의 학습 이메일 신청이며 광고 발송 기능은 없다. 목적이 바뀌면 관련 동의·고지부터 검토한다.
- `GET /api/public/service-info`: 공개할 운영자 이름, 문의 이메일, 정책 버전만 반환한다. prod는 실제 운영자/문의/Reply-To 설정 누락 시 기동을 거부한다. 문자열 검증으로 실제 수신함 존재를 보장하지는 않는다.

## 탈퇴

`DELETE /api/me`, JSON `{"confirmation":"DELETE"}`, 로그인 세션·CSRF가 필요하다. 클라이언트 userId는 받지 않는다. UI `/account.html`에서 삭제 확인을 거친다.

이메일 단위 PG advisory lock(토큰 생성·소비와 공통) → User 행 잠금 → 아직 소유권이 유효한 학습 발송(5분)/인증 발송(30초)이 없을 때 삭제한다. 인증 발송 확보 시에는 같은 잠금 안에서 해당 토큰의 존재·미소비·만료·동의 버전도 확인하므로, 탈퇴 후 늦게 준비된 이전 인증 메일은 시작하지 않는다. 처리 중이면 `409 ACCOUNT_BUSY`, UI는 최대 5분 뒤 재요청을 안내한다. 이미 Provider에 접수된 메일은 회수하지 못한다. 만료 소유권 뒤 늦은 기록 저장은 삭제된 계정을 복원하지 않는다.

삭제 대상: 계정, Subscription/Schedule, LetterDelivery/Dispatch(고정 payload·수신 주소·링크), 연결된 Provider 이벤트, 예약 대상, 인증 토큰/인증 발송 추적, 개발 계정 표시, 계정 기반 suppression. Letter/Revision/Topic 및 다른 회원은 유지한다. 현재 세션과 쿠키를 삭제하며 다른 브라우저의 이전 UUID 세션은 다음 요청에서 401로 무효화한다. 메모리 세션은 최대 30분 미사용 만료이며 재시작 때도 사라진다.

Hard Bounce/Complaint/Suppressed의 별도 **이메일 지문**은 재가입 우회 방지를 위해 90일 유지한다. SHA-256(정규화 주소+용도 prefix)이므로 추측 가능한 이메일의 사전 대입이 가능하며 익명 데이터가 아니다. DB/백업에 접근을 제한하고 로그·상태 API에 출력하지 않는다. V6 전 기존 계정 기반 차단도 마이그레이션부터 90일간 지문으로 이어간다. 일반 회원의 이메일 지문을 탈퇴 후 일괄 영구 보존하지 않는다. 기존 계정 기반 차단은 계정 유지 중에도 기존 정책대로 resume만으로 해제하지 않는다.

## 정리·보존

작은 DB를 대상으로 매시간 `PrivacyMaintenance.clean()`을 실행한다. 서비스 생성/발송 Scheduler 설정과 독립적인 개인정보 정리다.

| 정보 | 정리 기준 |
|---|---|
| auth_tokens | 10분 만료 후 다음 정리(최대 1시간 추가) |
| auth_rate_limits | 24시간 지난 버킷, 정리 주기 포함 최대 25시간 |
| auth_mail_requests / Provider 이벤트 | 30일 후 정리, 최대 1시간 추가 |
| SENT dispatch payload | 최초 호출 30일 후 `{}`로 교체. SENT/Revision/Provider ID와 구독 정지 동작 유지 |
| 미완료 dispatch | 재시도·결과 검토에 사용, 탈퇴 때 삭제 |
| recipient_suppressions | 90일 만료 후 정리. 조회는 만료 즉시 차단에서 제외 |
| 계정·구독·진도·동의 | 탈퇴 때 삭제 |
| DB 백업 | 운영자가 7일 이내 순환 삭제, 별도 복사본도 동일 |

인증 토큰 원문·인증 메일 payload는 DB에 저장하지 않는다. Sender는 HTTP 동안 메모리에서만 링크를 사용하며 자동 재전송하지 않는다. 실패/Timeout 때 토큰을 폐기하고 사용자가 새 링크를 요청한다. 이미 Provider에 접수된 링크를 회수하지 못하지만 폐기된 토큰으로 로그인할 수 없다.

## 국외 처리와 출시 전 사용자 확인

Resend는 미국에서 이메일 주소·본문·이벤트를 처리한다. 인증 링크도 이메일 본문에 들어간다. 공개 페이지에 국가/이전받는 자/항목/목적/시점·방법/기간/연락 경로/거부·철회와 영향을 안내한다. 실제 플랜·DPA·보관 기간과 운영자/문의 정보를 사용자가 확인한다. OpenAI 요청은 공통 Topic·출처·초안이며 회원 이메일·진도를 넣지 않는다. `store=false`라도 Provider의 보안 로그까지 즉시 삭제된다는 의미는 아니다.

수집·이용을 동의 근거로 설계했으며 모든 사이트에 같은 체크박스가 법적으로 의무라는 주장은 아니다. 보안용 제한·차단 지문의 최소 처리 필요성과 제한된 보존은 운영자가 확인할 정책이다. 이 구현을 법률 준수 인증으로 표현하지 않는다. 개인정보위 2026.4 작성지침의 공개 안내와 현행 법령을 참고했고, 사용자 운영 계약/실제 서버 설정까지 검증하지 않았다.

공식 근거:
- [개인정보위 처리방침 작성지침 2026.4](https://pipc.go.kr/np/cop/bbs/selectBoardArticle.do?bbsId=BS217&mCode=D010000000&nttId=12018)
- [개인정보 보호법 제15·16조](https://www.law.go.kr/LSW/lsLinkCommonInfo.do?chrClsCd=010202&lsJoLnkSeq=1029334879)
- [처리방침 제30조](https://www.law.go.kr/LSW/lsLinkCommonInfo.do?chrClsCd=010202&lsJoLnkSeq=1025127653)
- [국외 이전 고지 제28조의8](https://law.go.kr/lsLinkCommonInfo.do?lsJoLnkSeq=1033215841)
- [Resend 보관·위탁 안내](https://resend.com/security/gdpr)
