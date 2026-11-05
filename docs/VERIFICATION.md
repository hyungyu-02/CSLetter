# Milestone 1 검증 기록

검증일: **2026-10-09 (Asia/Seoul)**. 이 기록은 이번 로컬 작업에서 실행한 결과이며 운영 배포 증거가 아니다.

## 환경과 결과

| 항목 | 결과 |
|---|---|
| Java | Temurin 21.0.9; 해당 실행의 JAVA_HOME만 지정 |
| 빌드 | Gradle Wrapper 8.14.6, `clean build --no-daemon` 성공 |
| 자동화 테스트 | **43개 통과, 실패 0, 오류 0, 건너뜀 0** |
| 테스트 분류 | PostgreSQL 통합 테스트 36개, 순수 도메인 테스트 7개 |
| 테스트 DB | Testcontainers의 별도 `postgres:17` 임시 컨테이너 |
| 로컬 DB | Compose의 전용 PostgreSQL 17.11, localhost:55432 |
| Flyway | `V1__initial_domain.sql` 적용, `flyway_schema_history.success = true` |
| 테이블 | 7개 도메인 테이블과 Flyway 이력 테이블 확인 |
| JPA | Flyway 적용 후 `ddl-auto: validate`로 앱 기동 성공 |
| 패키지 실행 | 최종 `csletter-0.1.0-SNAPSHOT.jar` 실행 성공 |
| HTTP | localhost:18080의 `/actuator/health`: **200**, `{"status":"UP"}` |
| Git 제외 | `.env`, 빌드 결과가 `.gitignore`에 의해 제외됨 |

최종 빌드 로그는 `BUILD SUCCESSFUL in 10s`를 기록했다. 패키지 앱은 테스트와 별도로 Compose DB에 연결했으며 검증용 포트는 기본 8080 대신 18080을 사용했다. 이후 검증용 앱과 CSLetter DB 컨테이너를 중지하고 DB 볼륨은 보존했다.

## 요청된 시나리오와 증거

| 요구 시나리오 | 통과한 테스트 |
|---|---|
| 1. 신규 사용자 첫 Letter | `newUserStartsAtFirstLetter` |
| 2. A·B SENT 후 C | `sentAAndBSelectC` |
| 3. A·B 수신 후 중간 X 삽입 | `insertedLetterIsSelectedEvenBehindPreviouslySentPosition` |
| 4. X SENT 후 다음 미수신 | 위 중간 삽입 테스트에서 X 발송 후 C 선택까지 확인 |
| 5. ARCHIVED 제외 | `archivedLetterIsExcluded` |
| 6. PAUSED 대상 제외 | `pausedSubscriptionIsExcludedAndResumePreservesProgress` |
| 7. 실패 우선 처리 | `failedDeliveryIsRetriedBeforeNewlyInsertedLetter` |
| 8. Delivery 중복 방지 | `duplicateUserLetterIsRejectedByDatabase`, `preparingTwiceReusesOneDelivery` |
| 9. 순서 변경 후 ID·Delivery 유지 | `reorderedLetterRetainsIdAndDeliveryRelationship` |
| 10. Revision 수정 후 이력 유지 | `revisionChangePreservesSentHistoryAndNewUserGetsLatest` |

추가 검증: 사용자별 독립 진도, 구독 없는 사용자 제외, 요일 변경 후 시작 차단·다음 슬롯 재사용, 재시도 Revision 유지, 같은 슬롯·이전 슬롯 재실행 차단, 미생성·보류·DRAFT 콘텐츠 공백, 잘못된 상태 전이, 동시 준비·시작, 여섯 필수 UNIQUE와 Revision 소속 외래키, 순서 충돌 시 전체 롤백, KST·첫 슬롯·공휴일 판별.

## 발견하고 수정한 문제

최초 실행은 37개 중 8개 실패했다. 요일 집합의 null을 검사하려고 `Set.contains(null)`을 호출했으나 `Set.of(...)`가 생성한 불변 집합은 이 조회에 NullPointerException을 낼 수 있었다. 각 요소를 `day == null || day.getValue() > 5`로 검사하도록 수정했다. 추가 시나리오를 포함한 최종 전체 실행은 43개 모두 통과했다.

## 재실행과 검증 한계

```bash
# JDK 21과 Docker Engine이 실행된 상태에서
./gradlew clean build
```

HTML 보고서: `build/reports/tests/test/index.html`.
JUnit XML: `build/test-results/test/TEST-dev.csletter.DomainIntegrationTest.xml`, `TEST-dev.csletter.subscription.SubscriptionTest.xml`.

건너뛴 Milestone 1 테스트는 없다. 인증·외부 이메일·LLM·실제 스케줄러·Production은 구현 범위 밖이며 검증하지 않았다. 외부 exactly-once, PROCESSING 중단 복구, 대규모 성능을 현재 보장하지 않는다. 생성·발송 등 전체 서비스 완성 여부는 이 검증으로 판단하지 않는다.
