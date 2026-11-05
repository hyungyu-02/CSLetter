# Milestone 6 검증 기록

검증일: **2026-10-11 KST**. 현재 작업 디렉터리에서 Java21/Gradle Wrapper/Docker를 사용했다. 운영·Compose 기존 DB에 접속하지 않고 테스트마다 PostgreSQL17 임시 컨테이너를 사용했다.

## 최종 빌드·자동화 테스트

```bash
JAVA_HOME=/Users/hyungyu/.sdkman/candidates/java/21.0.9-tem \
GRADLE_USER_HOME=/private/tmp/csletter-gradle \
./gradlew clean build --console=plain
# 마지막 경계 시나리오 추가 후 전체 재검증
./gradlew build --console=plain
```

**BUILD SUCCESSFUL**, 마지막 빌드는 8개 Task 중 6개 실행·2개 최신 상태. 최종 JUnit XML에서 **338 tests, failures 0, errors 0, skipped 0**을 집계했다. 기존 274개 + 신규 64개다. 비용 발생 `live-llm` 태그는 일반 빌드에서 제외하며 해당 별도 테스트는 실행하지 않았다.

| 테스트 묶음 | 통과 |
|---|---:|
| 기존 도메인·인증·구독·이메일·LLM Adapter/검증/자료 수집 | 274 |
| SchedulerIntegrationTest | 51 |
| SchedulerConfigTest | 12 |
| AutomationMailpitIntegrationTest | 1 |
| **합계** | **338** |

로컬 결과: `build/reports/tests/test/index.html`, `build/test-results/test/TEST-*.xml`. 보고서 파일은 빌드 산출물이며 Git 제외다. 파라미터화된 실행은 각각 한 테스트로 센다.

## 실제 확인한 내용

- KST 월요일 02:00 생성과 평일 08:00 요일별 발송, 주말 제외, UTC Clock → KST 변환, @Scheduled의 명시적 cron/zone.
- 예약 첫 1분 외 새 슬롯 거부, 09:00 재시작 시 과거 슬롯 신규 생성 없음. 같은 슬롯 반복/동시 실행 시 새 Letter 중복 없음.
- 사용자별 진도·중간 삽입·ARCHIVED 제외·미작성 공백 유지, Source 없는 Topic 무호출·미작성 후보 없음과 Source 누락 구분.
- 생성 retry_at·1분/5분/30분·4회/cycle·DEFERRED 24시간·10분 만료 ABANDONED/UNKNOWN 복구. 생성 성공 후 슬롯 checkpoint 전 종료한 경우 다음 Topic을 중복 선택하지 않음. 선택 직후 다른 작업에서 공개/ARCHIVED된 Topic도 중복 생성·무한 슬롯 재시도 없이 종료.
- 발송 재시도 같은 Delivery/Revision/전체 요청/멱등 키 유지, 선택 시간 외 기존 실패 재시도, 5회 상한·23시간 기한·REVIEW 제외·429 Provider 공통 cooldown.
- 5분 만료 발송 소유권 복구, Provider 미호출 Delivery의 최신 구독 설정 재검사. 이전 날짜의 미호출 Delivery는 다음 실제 선택 슬롯까지 대기.
- 슬롯 일부 접수 후 checkpoint 전 종료·미처리 대상 복구, 목록 이후 가입자는 추가하지 않음, 25명 배치 후 나머지 대상 재개, 이전 날짜 미처리 대상 SLOT_EXPIRED.
- 대상별 DB 실패를 테스트 trigger로 유발하여 해당 대상 PENDING 보존, 다른 대상 발송 성공, trigger 제거 후 복구 성공.
- PAUSED/이메일 미인증/영구 차단 제외. Hard Bounce/Complaint 이벤트 후 구독 자동 정지, resume 이후에도 차단 유지. claim 이후 정지한 요청의 SENT 접수 결과 보존.
- 모든 Scheduler 기본 false, local Fake/Mailpit 및 prod 실제 Adapter 조건, test의 실제 과금 Adapter 거부, 잘못된 점검 간격 거부.
- 인증된 Actuator 집계 메트릭 조회, 비인증 401. 기존 인증/CSRF·dev API prod Bean 제외 테스트 모두 회귀 통과. 새 Scheduler 개발 HTTP API를 추가하지 않음.

## PostgreSQL·Flyway·JPA

모든 통합 컨텍스트에서 PostgreSQL17에 V1~V5를 적용하고 JPA `ddl-auto=validate`로 기동했다. 기존 마이그레이션 버전 기대값과 테스트 TRUNCATE만 V5 FK에 맞춰 갱신했다. V1~V4 파일은 변경하지 않았다.

업그레이드 테스트는 별도 임시 스키마에 V4까지만 적용하고 사용자·PAUSED 구독·Topic/ACTIVE Letter·Revision·SENT Delivery를 저장한 뒤 최신 migrate를 실행했다. **V5 한 개만 적용**, Flyway validate 성공, 기존 UUID/FK/본문/상태 유지, 새 슬롯 0개를 확인했다.

## Fake LLM + 실제 Mailpit + HTTP 서버

`AutomationMailpitIntegrationTest`는 **임시 Mailpit v1.31.4의 실제 SMTP**와 임시 PostgreSQL, Fake LLM/Fixture Source, RANDOM_PORT Spring Boot 서버를 사용했다.

1. 가상 일요일에 인증된 개발 계정과 Topic/Source·월/수 구독 Fixture 준비.
2. 가상 월요일 02:00 생성·검증 → 08:00 SMTP 발송.
3. 가상 수요일 02:00 두 번째 생성·검증 → 08:00 SMTP 발송.
4. 같은 콜백 반복 및 Recovery 반복 후 ACTIVE Letter 2개, PASSED 생성 2개, SENT Delivery 2개 유지.
5. Mailpit HTTP API에서 메일 총 2개와 각 HTML/Text의 CSLetter·Deque·핵심 답변·구독 문구 확인.
6. 실제 HTTP `/actuator/health` 200 UP, 비인증 `/actuator/metrics` 401 확인.

실제 시간이 될 때까지 기다리거나 OS 시각을 바꾸지 않았다. 테스트 종료 후 임시 Mailpit/DB·HTTP 서버는 정리됐다. GUI 브라우저에서 신규 화면을 수동 확인한 것은 아니며, M6에서는 새 화면을 만들지 않았다. HTML/텍스트 수신은 실제 Mailpit API로 검증했다.

## 미검증·운영 준비 경계

- OpenAI/Resend 실서비스, 실제 공식 문서·모델 품질/요금, 운영 도메인/DKIM/Webhook 네트워크는 이번에 호출·배포하지 않았다.
- 고정 Clock으로 콜백/슬롯 및 cron/zone을 검증했고 실제 평일 02:00/08:00까지 벽시계로 기다리는 장기 실행은 하지 않았다.
- 중단 상태/만료 lease/checkpoint를 DB·Clock으로 재현했다. 별도 프로세스를 kill하여 실제 OS 장애를 주입하는 실험은 하지 않았다.
- 대규모 부하·DB 전체 장기 장애·다중 인스턴스·홈서버 운영 환경·백업/복원·외부 알림은 미검증이다.
- 일반 커리큘럼 Topic/공식 Source 등록과 실제 콘텐츠 품질 검증이 필요하다. Source/콘텐츠 부족은 안전하게 보류한다.
- prod 인증 이메일 Provider가 아직 미연결이다. 실제 신규 가입 운영 전에 M7에서 연결해야 한다.
- 영구 실패/REVIEW/차단 해제는 자동화하지 않는다. 데이터 보존·암호화·탈퇴·정리, 세션 지속 여부와 Actuator 운영 접근 제어는 M7에서 결정한다.

자동화 실행 계약·환경변수·데이터 등록 방법은 [SCHEDULER.md](SCHEDULER.md)를 따른다.
