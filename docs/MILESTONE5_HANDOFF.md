# ChatGPT 전달용 현황 보고

CSLetter Milestone 5 작업이 완료됐어.

실제 구현 내용:
- 기존 M1~4(Java 21, Spring Boot 3.5.16, Security 세션/CSRF, PostgreSQL 17, Flyway, Gradle, Monolith)를 유지했다.
- 미작성 Topic 선택 → Source Retrieval → Writer → 별도 Reviewer → Rule Validator → Letter/Revision 1 공개 파이프라인을 구현했다. 관리자 승인·수동 콘텐츠 검수 단계는 없다.
- 기존 CurriculumService/ProgressService를 재사용한다. 검증 중 초안은 Letter가 아니며, 검증 성공 시만 ACTIVE로 공개한다. 기존 Letter UUID·Revision·SENT Delivery는 보존하고 자동 재발송하지 않는다.
- 실제 공식 문서 HTTP 수집기, OpenAI Responses API adapter, Fake LLM/Source Fixture, 개발용 생성 API·화면, 이력·모델/Prompt/사용량 기록을 추가했다.

주요 설계 결정과 이유:
- SourceRetriever/LlmProvider만 작은 교체 인터페이스로 두고 Writer/Reviewer Prompt와 모델 설정을 분리했다. AI 프레임워크·Vector DB·큐는 추가하지 않았다.
- 사용자가 확인한 생성 정책은 최초 1회 + 재생성 최대 3회, 총 4회/cycle이다. 한 호출은 한 시도이고 1분/5분/30분 Backoff·retry_at을 저장한다. 4회 실패·영구 오류는 DEFERRED, 24시간 후 새 cycle을 시작할 수 있다. 정기 실행은 아직 없다.
- Topic 잠금·10분 작업 소유권·DB UNIQUE로 중복 공개를 막는다. HTTP/LLM 동안 DB 트랜잭션을 유지하지 않는다. 만료 작업은 ABANDONED/미확인 호출 UNKNOWN으로 복구하며 늦은 이전 작업자는 공개할 수 없다.
- 보류 뒤 Topic을 먼저 생성할 수 있지만 발송은 앞선 공백을 건너뛰지 않는다. 보류 Topic이 나중에 성공하면 현재 Topic 순서에 삽입된다.
- 실제 자료는 HTTPS 공식 호스트 허용 목록·연결 시 DNS 공개 IP 검사·TLS·리다이렉트 금지·256 KiB/15초 제한을 적용한다. Topic당 1~3개, 텍스트 150~12,000자다. 외부 문서/초안/피드백은 지시가 아닌 데이터로 취급한다.
- strict JSON을 로컬에서 재검사하고 Reviewer PASS와 이슈 목록의 일관성을 검사한다. Rule은 제목, 300~12,000자 본문, 한국어, 소제목, 코드 fence, HTML/이미지/위험 링크 금지, 이번에 실제 수집한 출처를 검사한다.

DB/API 변경:
- 기존 V1~V3는 수정하지 않고 V4__letter_generation.sql을 추가했다.
- topic_sources, topic_generation_jobs, generation_attempts, generation_sources, generation_calls, generation_provider_limits, development_generation_topics 테이블을 추가했다. 생성 메타데이터는 JDBC, 기존 도메인은 JPA다.
- 개발 API: POST /api/dev/generation/fixture, POST /api/dev/generation/next, POST /api/dev/generation/topics/{id}, GET /api/dev/generation/topics/{id}, GET /api/dev/generation/topics/{id}/revision.
- 화면 /dev/generation. local/test이며 !prod, Fake Provider, csletter-demo@example.com 세션, 개발 Topic 표시, CSRF를 모두 요구한다. 일반 Topic/사용자 데이터/Delivery는 변경하지 않는다.
- 내부 서비스 generateNext()/generate(topicId)는 일반 커리큘럼에서 실행할 수 있다. 자료 등록은 GenerationStore.addSource(topicId,url,null)이며 운영 관리자 API는 없다.

검증 결과:
- 전체 build 성공. 기존 156개 + 신규 118개 = 총 274개 자동화 테스트 통과, 실패 0·생략 0. 실제 PostgreSQL Testcontainers 통합 테스트를 포함한다.
- 정상 생성, Markdown/Revision 연결, Writer/Reviewer/Rule/Source/DB 실패, 4회 보류, cooldown, 동시 중복 방지, 서버 종료 복구, 늦은 작업자 차단, 공백·복구 삽입, 기존 Delivery 보존, 인증/구독/메일 회귀를 검증했다.
- 로컬 V3→V4와 JPA validate·Health UP, 브라우저 Magic Link→Fixture→두 Topic 생성→중복 요청→Revision 조회·잘못된 UUID를 확인했다. 기존 로컬 Delivery 2건의 핵심 필드가 전후 동일했다.
- 구현 수집기로 Oracle Deque 공식 문서를 실제 HTTP로 수집했다(LIVE, 12,000자). 브라우저 생성은 직접 작성한 자료 FIXTURE와 Fake LLM이다.

외부 API·설정 상태:
- 실제 유료 OpenAI/Resend 호출·Production 배포는 하지 않았다. OpenAI adapter는 공식 Responses Structured Outputs 문서와 localhost Mock HTTP로 검증했다.
- 기본 generation Provider disabled, local은 fake로 고정한다. nonlocal OpenAI는 OPENAI_API_KEY, LETTER_WRITER_MODEL, LETTER_REVIEWER_MODEL을 명시해야 한다. 모델명/가격은 임의로 고정하지 않았다.
- Writer/Reviewer Prompt 기본 writer-v1/reviewer-v1, 기본 호출 제한 60초/output 6,000토큰. 호출별 실제 모델·입력/캐시 입력/출력 토큰을 기록하고 미확인 사용량은 NULL이다. 금액 자동 계산은 없다.
- 별도 유료 LiveGenerationIntegrationTest는 기본 테스트에서 제외한다. 환경변수·모델/Key를 주입하고 CSLETTER_RUN_LIVE_LLM=true ./gradlew liveLlmTest로만 실행한다. 이번에는 미실행이다.

남은 제약과 주의사항:
- 실제 모델 품질·Structured Outputs 모델 호환성·가격/예산은 미검증이다. Fake Reviewer PASS는 실제 기술적 사실 검증이 아니다. LLM 검토·Rule로 사실 정확성/독창성/Prompt Injection 방어를 완벽히 보장하지 않는다.
- 허용 호스트 중 Oracle 한 페이지의 실제 수집만 확인했다. UTF-8, 리다이렉트/query/fragment 금지, 앞 12,000자 절단 때문에 다른 문서의 구조/범위를 추가 확인해야 한다.
- DB 전체 중단 시 실패 기록 저장도 불가능하며, 기존 PROCESSING 만료 후 복구한다. LLM 응답 후 서버 종료는 추가 유료 호출을 유발할 수 있고 외부 exactly-once는 보장하지 않는다.
- 일반 커리큘럼 Topic에는 공식 Source 참조를 연결해야 한다. 이번 단계는 개발 Fixture 두 Topic만 제공하며 수백 개 질문/콘텐츠를 자동 생성하지 않았다.
- 정기 스케줄러·자동 재시도 순회·생성/시도 보존 정리·운영 관측·홈서버 배포는 미구현이다. 문서는 README, LETTER_GENERATION, PRODUCT_SPEC, DOMAIN_MODEL, ARCHITECTURE, ROADMAP, AGENTS, VERIFICATION_M5에 반영했다.

Milestone 6 진행 시 참고/추천:
- 평일 KST 02:00 생성, 선택 평일 KST 08:00 발송의 예약 실행·동일 슬롯 중복 방지·재시도 순회·소유권 만료 복구를 추가한다. 공휴일에도 발송하며 과거 슬롯 소급 발송은 하지 않는다.
- LetterGenerationService의 한 시도/Backoff/cooldown/DEFERRED cycle을 재사용하고 외부 호출을 긴 트랜잭션으로 감싸지 않는다.
- M4의 SENT=Provider 접수, 고정 Revision/전체 요청/멱등 키, 5분 발송 소유권, 최대 5회·23시간 안전 기한·REVIEW 보류·지속 수신자 차단을 유지한다. 생성 정책의 10분·4회와 혼동하지 않는다.
- 콘텐츠 공백·실패 Delivery·PROCESSING·REVIEW를 건너뛰지 않는다. 단일 인스턴스 Monolith를 유지하고 큐/Redis/배포를 임의로 확장하지 않는다.
- Fake Provider+고정 Clock+PostgreSQL로 시간 경계와 재실행을 검증하고, 실제 유료 LLM/Resend는 사용자의 별도 명시 요청이 있어야 호출한다.

위 내용을 바탕으로 현재 개발 상태를 검토하고,
다음 Milestone 6의 작업 지시용 프롬프트를 작성해줘.

기존 CSLetter 정책과 아키텍처를 유지하고,
불필요한 범위 확장을 하지 않도록 해줘.

그리고 다음에도 동일한 방식으로 Codex가
ChatGPT 전달용 현황 보고 프롬프트를
자동으로 작성하도록 지시해줘.
