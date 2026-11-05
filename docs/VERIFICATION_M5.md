# Milestone 5 검증 기록

검증일: 2026-10-11, 로컬 macOS · JDK 21.0.9 · PostgreSQL 17.

## 전체 빌드·자동화 테스트

`./gradlew clean build` 성공 후 최종 Timeout 분류/화면 수정까지 `./gradlew build`로 다시 검증했다. 최종 결과: **274개 성공, 실패 0, 생략 0**. 유료 `live-llm` 태그의 별도 테스트 1개는 기본 테스트에서 제외했으며 실행하지 않았다.

| 테스트 클래스 | 개수 |
|---|---:|
| DomainIntegrationTest | 36 |
| AuthIntegrationTest | 26 |
| SubscriptionApiIntegrationTest | 33 |
| SubscriptionTest | 7 |
| EmailDeliveryIntegrationTest | 35 |
| EmailRenderingSecurityTest | 3 |
| ResendMailProviderTest | 16 |
| GenerationIntegrationTest | 31 |
| GenerationValidationTest | 55 |
| OpenAiLlmProviderTest | 20 |
| SourceRetrieverTest | 12 |
| **합계** | **274** |

기존 M1~4의 156개 + 신규 118개다. JUnit XML을 집계했으며 추정치가 아니다. 보고서는 `build/reports/tests/test/index.html`, XML은 `build/test-results/test/`다.

- Testcontainers의 **전용 임시 PostgreSQL 17**에서 V1~V4 적용·JPA validate·FK·작업/시도 UNIQUE·발행 롤백을 확인했다. 기존 V1~V3 파일은 수정하지 않았다.
- 정상 Markdown·Revision 1·출처/모델/Prompt/사용량 기록, Writer/Reviewer 오류, Reviewer 거절 후 재생성, 잘못된 Reviewer 형식, Rule 실패, 가짜/없는 출처 차단을 검증했다.
- 총 4회 실패 후 DEFERRED, retry_at·Provider cooldown, 뒤 Topic 생성과 앞선 발송 공백 유지, 보류 Topic 복구 후 현재 순서로 삽입을 검증했다.
- 두 동시 요청에서 Writer/Reviewer 한 쌍만 호출, 미검증 콘텐츠 비노출, 소유권 만료/ABANDONED 복구, 늦은 이전 작업자의 공개 거부, 생성 중 순서 변경/보관을 검증했다.
- DB INSERT 실패는 Letter/Revision/Topic 변경을 롤백한 뒤 DB_SAVE 실패로 기록하고 다음 호출로 복구했다. 기존 SENT Delivery/Revision 관계 유지도 확인했다.
- 개발 API 인증·CSRF·지정 계정/Fixture 범위, prod+local+test 동시 프로필에서 개발 Bean 제외를 검증했다.
- 순수 검증 테스트: JSON 중복 key/추가 필드/타입/모순, HTML/이미지/위험 링크/fence/길이/한국어, SSRF URL/사설·특수 IP 차단.
- HTTP Provider는 **localhost 서버만** 사용했다. strict schema 요청·메타데이터/사용량·400/401/403/404/422·408/5xx·429·refusal/incomplete·큰 본문·헤더/본문 Timeout·인터럽트를 검증했다.
- Source 단위 테스트는 Mock HTTP 응답으로 HTML 본문 추출·리다이렉트/오류·크기/타입/최소 길이·안전 오류 코드·HTTP 전 URL 차단을 검증했다.

개발 중 Mock 재설정과 순수 테스트의 Java Time JSON 모듈 누락을 수정했다. 최종 테스트 결과에 미해결 실패는 없다.

## 로컬 앱·브라우저

기존 로컬 PostgreSQL 데이터를 유지하고 Mailpit과 앱을 임시 포트 18080에서 실행했다. 기존 V3 DB에 V4가 정상 적용됐으며 JPA validate·`GET /actuator/health` 200 `{"status":"UP"}`를 확인했다.

브라우저에서 실제 Magic Link 요청 → Mailpit → 요청한 브라우저의 확인 POST → 로그인 → `/dev/generation`을 확인했다.

- 개발 Topic 준비 → 지정 Topic 생성 → 다음 Topic 생성: 두 작업 모두 SUCCEEDED, 각 시도 1/PASSED, Reviewer PASS, Rule 이슈 없음.
- 자료는 FIXTURE, 모델은 fake-writer-v1/fake-reviewer-v1, 사용량은 NULL로 구분됐다.
- 같은 Topic 재요청과 Fixture 재준비는 중복 Letter/Revision/시도를 만들지 않았다.
- 발행 Revision 1의 제목·Markdown·코드·공식 자료 링크를 화면에서 조회했다. 긴 JSON과 본문은 줄바꿈하며 이전 성공 결과는 오류 요청 시 지웠다.
- 잘못된 UUID는 INVALID_TOPIC_ID, 비인증 API는 HTTP 401/UNAUTHENTICATED였다.
- 수동 생성 전후 기존 Delivery **2건의 id/letter_id/revision_id/status를 비교해 동일함**을 확인했다. Letter는 기존 2개 + 개발 생성 2개이며 메일 발송은 하지 않았다.

화면 증거: [생성 성공 화면](images/m5-generation.png). 확인용 앱·Compose 컨테이너와 임시 브라우저는 작업 후 중지/정리했다. DB 볼륨과 생성한 로컬 Fixture/기존 데이터는 보존했다.

## 실제 자료 수집·미검증 경계

구현한 `HttpSourceRetriever`를 별도로 실행해 [Oracle Java 21 Deque 공식 문서](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Deque.html)를 실제 HTTP로 수집했다. 결과는 **LIVE**, 제목 `Deque (Java SE 21 & JDK 21)`, 전달 텍스트 12,000자였다. 이는 별도 수집 smoke 검증이며 274개 JUnit 집계에 포함하지 않았다.

실제 OpenAI·Resend API, Production 배포, 정기 생성/발송·자동 재시도 실행은 수행하지 않았다. OpenAI 계약은 공식 문서와 localhost Fake 응답으로 검증했다. **실제 모델 생성 품질·서비스 자격 증명·사용량 비용·모델별 Structured Outputs 호환성은 유료 live 테스트 실행 전이다.** Fake Reviewer PASS를 실제 사실 정확성 검증으로 해석하지 않는다.

자료 허용 호스트 중 Oracle 한 페이지의 실제 수집만 확인했다. 다른 호스트·페이지 구조·문서 절단 품질·네트워크 운영 환경은 각각 추가 확인이 필요하다. 테스트·로컬 앱 Health는 운영 배포 증거가 아니다.
