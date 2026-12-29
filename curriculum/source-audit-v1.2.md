# 커리큘럼 출처 점검 보고서 (topics v1.2)

> 점검일 2026-12-03 · 대상 `curriculum/topics_v1.2_part1~4.json` 400개 토픽, 고유 URL 156개
> 이 보고서의 순번은 v1.2 기준입니다. 현재 파일은 `topics_v1.3_part1~5.json`이고, 순번이 바뀐 내용은 `reorder-v1.3.sql`에 있습니다.

## 요약

| 판정 | 토픽 수 | 의미 |
|---|---|---|
| 🔴 불일치 | **73** | 출처가 질문의 핵심을 다루지 않음. 이 중 **31개**는 허용 도메인에 대체 자료가 없음 |
| 🟡 약함 | 126 | 관련은 있으나 랜딩 페이지·부분 커버·특정 제품 한정 |
| 🟢 적합 | 201 | 질문을 직접 다루는 공식 문서 |
| ⛔ 깨진 URL | URL 9개 → 토픽 32개 | HTTP 200이 아님(리다이렉트 또는 404) |

- **초반 집중:** 처음 20개 토픽 중 **10개**가 🔴입니다(3, 4, 5, 9, 11, 12, 16, 17, 18, 19번). 신규 구독자가 받는 첫 몇 주 분량입니다.
- **카테고리 편중:** 🔴는 컴퓨터 구조, 운영체제, Linux, JPA, 관측성에 몰려 있습니다. Java API 문서로 OS·하드웨어 원리를 대신하려 한 경우가 대부분입니다.
- **중복:** 거의 같은 질문이 20쌍 있습니다(맨 아래 표).

## 왜 중요한가: 코드상 영향

1. **생성이 순서대로만 진행됩니다.** `GenerationStore.firstIncompleteTopic`이 가장 앞의 미완료 토픽만 생성 대상으로 고르고, `ScheduledJobStore.generationMayRun`은 그 외 토픽을 막습니다.
2. **실패한 토픽은 영원히 재시도됩니다.** 4회 실패하면 `DEFERRED`로 바뀌고 24시간 뒤 `cycle+1`로 다시 시작합니다(`GenerationStore.failJob`, `claim`). 자동으로 건너뛰거나 보관(ARCHIVED)으로 넘기는 경로가 없습니다.
3. **발송도 같이 멈춥니다.** `ProgressService.nextLetter`는 앞 순서에 미생성 토픽이 있으면(`countUnavailableBefore > 0`) 다음 편을 보내지 않습니다.
4. **기본 모드(web)에서도 위험은 남습니다.** researcher 프롬프트는 seed URL이 맞지 않으면 다른 자료를 찾으라고 지시합니다. 하지만 검색은 `SourcePolicy.HOSTS` 16개 도메인으로 제한됩니다(`allowed_domains`). 그래서 🔴 중 대체 자료가 없는 31개는 근거 부족으로 Reviewer 탈락이나 `RESEARCH_MISSING_WEB_EVIDENCE`가 날 가능성이 높습니다.
5. **고정 출처 모드에서는 깨진 URL이 곧 실패입니다.** `HttpSourceRetriever`는 `disableRedirectHandling()`을 쓰므로 301·302·404 URL은 바로 `SOURCE_HTTP_ERROR`(재시도 안 함)가 되고, 토픽이 DEFERRED로 바뀝니다.

→ 앞쪽 토픽 하나(예: 3번 CPU 명령어 사이클)가 계속 실패하면 **전체 구독자의 생성과 발송이 멈출 수 있습니다.**

## 카테고리별 분포

| 카테고리 | 🔴 | 🟡 | 🟢 |
|---|---|---|---|
| 컴퓨터 구조·시스템 기초 | 11 | 7 | 2 |
| Linux·시스템 프로그래밍 | 9 | 9 | 2 |
| 운영체제·동시성 | 8 | 5 | 7 |
| 분산 시스템·신뢰성 | 7 | 9 | 4 |
| Java·JVM | 6 | 4 | 10 |
| Spring·JPA | 6 | 2 | 12 |
| Observability·운영 | 5 | 14 | 1 |
| CI/CD·IaC·배포 | 4 | 7 | 9 |
| 자료구조·알고리즘 | 4 | 3 | 13 |
| 인증·애플리케이션 보안 | 3 | 6 | 11 |
| 시스템 설계·아키텍처 | 2 | 14 | 4 |
| 클라우드·인프라 | 2 | 5 | 13 |
| 테스트·디버깅·성능 최적화 | 1 | 11 | 8 |
| 백엔드·API 설계 | 1 | 10 | 9 |
| 캐시·메시징·비동기 처리 | 1 | 8 | 11 |
| HTTP·웹 인프라 | 1 | 2 | 17 |
| 데이터베이스·SQL | 1 | 2 | 17 |
| Docker·컨테이너 | 1 | 1 | 18 |
| 컴퓨터 네트워크 | 0 | 6 | 14 |
| Kubernetes | 0 | 1 | 19 |

## ⛔ 깨진 URL (P0, 기계적으로 고칠 수 있음)

| 현재 URL | 상태 | 교체 후보 | 영향 토픽 |
|---|---|---|---|
| https://docs.docker.com/engine/containers/ | 404 | https://docs.docker.com/engine/containers/start-containers-automatically/ (재시작 정책) 또는 https://docs.docker.com/engine/containers/run/ | 36, 371 |
| https://docs.docker.com/get-started/docker-concepts/the-basics/what-is-a-container/ | 301 → /learn/content/what-is-a-container/ | https://docs.docker.com/learn/content/what-is-a-container/ | 10, 18, 141 |
| https://docs.docker.com/get-started/docker-concepts/the-basics/what-is-an-image/ | 301 → **컨테이너** 페이지로 이동(내용 불일치) | https://docs.docker.com/engine/storage/drivers/ (레이어), 이미지 개념 페이지는 재탐색 필요 | 45, 54 |
| https://docs.docker.com/get-started/docker-concepts/the-basics/what-is-a-registry/ | 301 → **컨테이너** 페이지로 이동(내용 불일치) | https://docs.docker.com/docker-hub/repos/ | 99, 190, 195 |
| https://docs.aws.amazon.com/vpc/latest/userguide/VPC_Subnets.html | 301 → how-it-works.html | https://docs.aws.amazon.com/vpc/latest/userguide/configure-subnets.html | 23, 204 |
| https://docs.aws.amazon.com/wellarchitected/latest/framework/welcome.html | 301 → framework.html | https://docs.aws.amazon.com/wellarchitected/latest/framework/framework.html | 184, 309, 311, 326, 328, 350 |
| https://docs.aws.amazon.com/wellarchitected/latest/reliability-pillar/welcome.html | 301 → framework/reliability.html | https://docs.aws.amazon.com/wellarchitected/latest/framework/reliability.html | 178, 222, 227, 233, 238, 325, 327, 338, 344, 348, 355 |
| https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/management/MemoryMXBean.html | 302 → Java 26 루트(모듈 경로 오류: java.base가 아니라 java.management) | 주제 불일치이므로 교체(아래 🔴 참고) | 38, 56 |
| https://kubernetes.io/docs/tasks/run-application/horizontal-pod-autoscale/ | 301 → concepts/workloads/autoscaling/… | https://kubernetes.io/docs/concepts/workloads/autoscaling/horizontal-pod-autoscale/ | 342 |

## 🔴 불일치 — 교체 후보 있음 (P0)

교체 후보 URL은 모두 `SourcePolicy.HOSTS` 안에 있고, 2026-12-03에 리다이렉트 없이 HTTP 200을 받는 것을 확인했습니다. 다만 **본문이 질문을 충분히 다루는지는 사람이 한 번 더 확인해야 합니다.**

> ⚠️ OSTEP(`pages.cs.wisc.edu`) 후보는 PDF입니다. 고정 출처 모드에서는 `HttpSourceRetriever`가 `text/html`·`text/plain`만 받으므로 `SOURCE_CONTENT_TYPE`으로 실패합니다. 웹 리서치 모드(기본값)의 seed로만 쓸 수 있습니다. 고정 모드도 지원하려면 man7 HTML 페이지를 우선하세요.

| # | 카테고리 | 질문 | 문제 | 교체 후보 |
|---|---|---|---|---|
| 4 | 운영체제·동시성 | 프로세스와 스레드는 무엇을 공유하고 무엇을 독립적으로 가지나요? | Java Process/Thread API — OS의 프로세스·스레드 자원 공유 모델을 설명하지 않음 | https://pages.cs.wisc.edu/~remzi/OSTEP/threads-intro.pdf<br>https://pages.cs.wisc.edu/~remzi/OSTEP/cpu-intro.pdf |
| 5 | Linux·시스템 프로그래밍 | 애플리케이션은 시스템 콜을 통해 커널에 어떤 작업을 요청하나요? | Process/Files API — 시스템 콜 개념 없음 | https://man7.org/linux/man-pages/man2/syscalls.2.html<br>https://man7.org/linux/man-pages/man2/intro.2.html |
| 9 | Java·JVM | Java의 객체지향 특징과 캡슐화는 유지보수에 어떻게 도움이 되나요? | JVM 런타임 구조 — OOP·캡슐화 내용 없음 | https://docs.oracle.com/javase/tutorial/java/concepts/index.html |
| 12 | 운영체제·동시성 | 사용자 모드와 커널 모드는 왜 분리되어 있나요? | java.lang.Process — 사용자/커널 모드 없음 | https://pages.cs.wisc.edu/~remzi/OSTEP/cpu-mechanisms.pdf |
| 17 | Java·JVM | 인터페이스와 추상 클래스는 어떤 기준으로 선택하나요? | JVM 런타임 구조 — 인터페이스/추상 클래스 선택 기준 없음 | https://docs.oracle.com/javase/tutorial/java/IandI/abstract.html |
| 18 | Docker·컨테이너 | Linux Namespace는 프로세스에 어떤 뷰를 제공하나요? | Docker 입문 페이지(깨진 URL) — Linux namespace 상세 없음 | https://man7.org/linux/man-pages/man7/namespaces.7.html |
| 21 | 운영체제·동시성 | Context Switching은 어떤 상황에서 발생하고 비용은 무엇인가요? | Thread API — 컨텍스트 스위칭 메커니즘·비용 없음 | https://pages.cs.wisc.edu/~remzi/OSTEP/cpu-mechanisms.pdf |
| 22 | Linux·시스템 프로그래밍 | fork·exec 모델은 서버의 프로세스 생성과 어떤 관계가 있나요? | java.lang.Process — fork/exec 모델 없음 | https://man7.org/linux/man-pages/man2/fork.2.html<br>https://man7.org/linux/man-pages/man2/execve.2.html<br>https://pages.cs.wisc.edu/~remzi/OSTEP/cpu-api.pdf |
| 30 | 운영체제·동시성 | 동시성과 병렬성은 어떻게 구분하나요? | Thread API — 동시성/병렬성 구분 없음 | https://pages.cs.wisc.edu/~remzi/OSTEP/threads-intro.pdf |
| 39 | 운영체제·동시성 | CPU 스케줄링에서 응답 시간과 처리량 사이에는 어떤 트레이드오프가 있나요? | ThreadPoolExecutor — OS CPU 스케줄링 없음 | https://pages.cs.wisc.edu/~remzi/OSTEP/cpu-sched.pdf |
| 40 | Linux·시스템 프로그래밍 | 파일 디스크립터는 무엇이며 서버에서 고갈되면 어떤 증상이 발생하나요? | Files/Process API — 파일 디스크립터·고갈(RLIMIT_NOFILE) 없음 | https://man7.org/linux/man-pages/man2/getrlimit.2.html |
| 47 | 컴퓨터 구조·시스템 기초 | 시간적 지역성과 공간적 지역성은 실제 프로그램에서 어떻게 나타나나요? | ArrayList/LinkedList — 지역성 개념 없음 | https://pages.cs.wisc.edu/~remzi/OSTEP/vm-tlbs.pdf |
| 48 | 운영체제·동시성 | 가상 메모리는 어떤 문제를 해결하고 페이지 폴트는 언제 발생하나요? | MappedByteBuffer — 가상 메모리·페이지 폴트 원리 없음 | https://pages.cs.wisc.edu/~remzi/OSTEP/vm-intro.pdf<br>https://pages.cs.wisc.edu/~remzi/OSTEP/vm-beyondphys.pdf |
| 49 | Linux·시스템 프로그래밍 | 파일 시스템의 경로와 Inode는 어떤 역할을 하나요? | Files API — inode 없음 | https://man7.org/linux/man-pages/man7/inode.7.html<br>https://pages.cs.wisc.edu/~remzi/OSTEP/file-implementation.pdf |
| 57 | 운영체제·동시성 | 프로세스의 힙과 스택은 어떤 용도로 사용되나요? | JVM 런타임 영역 — OS 프로세스 주소 공간의 힙/스택이 아님 | https://pages.cs.wisc.edu/~remzi/OSTEP/vm-api.pdf |
| 62 | Java·JVM | 제네릭은 어떤 문제를 해결하고 타입 소거는 무엇인가요? | JVM 런타임 구조 — 제네릭·타입 소거 없음 | https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html<br>https://docs.oracle.com/javase/tutorial/java/generics/erasure.html |
| 66 | 운영체제·동시성 | Race Condition은 어떤 상황에서 발생하나요? | Thread API — 경쟁 조건 설명 빈약 | https://pages.cs.wisc.edu/~remzi/OSTEP/threads-intro.pdf |
| 67 | Linux·시스템 프로그래밍 | 프로세스에 신호를 보내는 것과 정상 종료는 어떤 차이가 있나요? | ProcessHandle — 시그널 개념 없음 | https://man7.org/linux/man-pages/man7/signal.7.html |
| 71 | Java·JVM | Checked Exception과 Unchecked Exception은 어떻게 구분하나요? | JVM 런타임 구조 — checked/unchecked 규칙 없음 | https://docs.oracle.com/javase/specs/jls/se21/html/jls-11.html |
| 94 | Linux·시스템 프로그래밍 | Socket은 파일 디스크립터와 어떤 관계를 가지나요? | SocketChannel — 소켓과 fd의 관계 없음 | https://man7.org/linux/man-pages/man7/socket.7.html |
| 101 | 컴퓨터 구조·시스템 기초 | 컨텍스트 전환과 CPU 캐시의 관계는 무엇인가요? | Thread API — 컨텍스트 스위칭과 CPU 캐시의 관계 없음 | https://pages.cs.wisc.edu/~remzi/OSTEP/cpu-mechanisms.pdf |
| 110 | 컴퓨터 구조·시스템 기초 | 인터럽트와 예외는 어떻게 다르고 OS에 왜 필요한가요? | JVM 명령어 집합 — 하드웨어 인터럽트·트랩 없음 | https://pages.cs.wisc.edu/~remzi/OSTEP/cpu-mechanisms.pdf |
| 112 | Linux·시스템 프로그래밍 | Select·Poll·Epoll의 이벤트 통지 방식은 어떤 문제를 해결하나요? | Java Selector — select/poll/epoll 없음 | https://man7.org/linux/man-pages/man7/epoll.7.html<br>https://man7.org/linux/man-pages/man2/select.2.html |
| 116 | Java·JVM | JIT 컴파일은 Java 성능을 어떻게 개선하나요? | JVM 명세 — JIT은 명세 범위 밖 | https://docs.oracle.com/en/java/javase/21/vm/java-virtual-machine-technology-overview.html |
| 155 | 인증·애플리케이션 보안 | OpenID Connect와 OAuth 2.0은 목적이 어떻게 다른가요? | RFC 6749 — OpenID Connect 정의 없음 | https://docs.spring.io/spring-security/reference/servlet/oauth2/login/index.html |
| 162 | 캐시·메시징·비동기 처리 | Redis 장애 시 DB로 요청이 몰리는 문제를 어떻게 완화하나요? | Redis eviction — Redis 장애 시 DB 쏠림 대응 아님 | https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/circuit-breaker.html |
| 170 | 인증·애플리케이션 보안 | XSS 공격이 세션 및 사용자 데이터에 미치는 영향은 무엇인가요? | CSRF 페이지 — XSS가 아님 | https://developer.mozilla.org/en-US/docs/Web/Security/Attacks/XSS |
| 173 | 백엔드·API 설계 | 요청 추적 ID는 여러 계층의 로그를 연결하는 데 어떻게 활용하나요? | Spring MVC 개요 — 요청 추적 ID 없음 | https://docs.aws.amazon.com/xray/latest/devguide/aws-xray.html |
| 180 | CI/CD·IaC·배포 | CI와 CD는 각각 어떤 목표를 가지며 어디서 구분하나요? | Docker GitHub Actions 빌드 가이드 — CI/CD 개념 정의 없음 | https://docs.aws.amazon.com/wellarchitected/latest/devops-guidance/devops-guidance.html |
| 184 | 클라우드·인프라 | IaaS·PaaS·SaaS는 운영 책임을 어떻게 나누나요? | Well-Architected 소개(깨진 URL) — IaaS/PaaS/SaaS 없음 | https://docs.aws.amazon.com/whitepapers/latest/aws-overview/types-of-cloud-computing.html |
| 197 | Observability·운영 | Distributed Trace는 서비스 간 요청 경로를 어떻게 추적하나요? | CloudWatch 소개 — 분산 트레이싱 없음 | https://docs.aws.amazon.com/xray/latest/devguide/aws-xray.html |
| 202 | Observability·운영 | Correlation ID와 Trace ID를 함께 사용하면 어떤 이점이 있나요? | CloudWatch 소개 — Correlation/Trace ID 없음 | https://docs.aws.amazon.com/xray/latest/devguide/aws-xray.html |
| 218 | 분산 시스템·신뢰성 | Leader Election은 어떤 조정 문제를 해결하나요? | PostgreSQL HA — 리더 선출 메커니즘 없음 | https://kubernetes.io/docs/concepts/architecture/leases/ |
| 223 | 분산 시스템·신뢰성 | 클라이언트 타임아웃 이후 서버의 작업 상태는 왜 불확실할 수 있나요? | SQS 소개 — 타임아웃 후 서버 상태 불확실성 없음 | https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/retry-backoff.html |
| 228 | 분산 시스템·신뢰성 | 재시도와 Exponential Backoff에 Jitter를 추가하는 이유는 무엇인가요? | SQS 소개 — Backoff·Jitter 없음 | https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/retry-backoff.html<br>https://docs.aws.amazon.com/sdkref/latest/guide/feature-retry-behavior.html |
| 251 | Linux·시스템 프로그래밍 | 서버의 CPU 사용량이 비정상적으로 증가하면 어떤 순서로 조사하나요? | CloudWatch 소개 — Linux 서버 CPU 조사 절차 없음 | https://man7.org/linux/man-pages/man5/proc.5.html |
| 253 | HTTP·웹 인프라 | Cookie의 속성은 세션 유지와 보안에 어떤 영향을 주나요? | RFC 9110 — 쿠키는 RFC 6265 범위 | https://www.rfc-editor.org/rfc/rfc6265.html<br>https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/Cookies |
| 258 | 컴퓨터 구조·시스템 기초 | 가상 주소와 물리 주소는 왜 분리되며 어떤 이점이 있나요? | JVM 런타임 구조 — 가상/물리 주소 없음 | https://pages.cs.wisc.edu/~remzi/OSTEP/vm-intro.pdf |
| 291 | 인증·애플리케이션 보안 | SSRF를 막으려면 URL뿐 아니라 DNS·Redirect·IP를 왜 검증해야 하나요? | VPC 소개 — SSRF 없음 | https://developer.mozilla.org/en-US/docs/Web/Security/Attacks/SSRF |
| 334 | 분산 시스템·신뢰성 | Transactional Outbox는 DB 변경과 이벤트 발행의 간극을 어떻게 줄이나요? | WAL 소개(DB 내구성) — Outbox 패턴이 아님 | https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/transactional-outbox.html |
| 339 | 분산 시스템·신뢰성 | Saga 패턴은 여러 서비스의 트랜잭션을 어떻게 조정하나요? | SQS + 격리 수준 — Saga 없음 | https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/saga-orchestration.html<br>https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/saga-choreography.html |
| 371 | Linux·시스템 프로그래밍 | systemd와 컨테이너 재시작 정책은 각각 무엇을 관리하나요? | 깨진 Docker URL(404) — systemd 없음 | https://man7.org/linux/man-pages/man5/systemd.service.5.html<br>https://docs.docker.com/engine/containers/start-containers-automatically/ |

## 🔴 불일치 — 허용 도메인에 대체 자료 없음 (P0, 결정 필요)

아래 토픽은 출처 교체만으로는 해결되지 않습니다. 셋 중 하나를 골라야 합니다. (a) `SourcePolicy.HOSTS`에 도메인을 추가한다, (b) 질문을 허용 자료가 다루는 범위로 바꾼다, (c) 토픽을 `ARCHIVED`로 돌리거나 뒤로 미룬다.

| # | 카테고리 | 질문 | 문제 |
|---|---|---|---|
| 3 | 컴퓨터 구조·시스템 기초 | CPU가 명령어를 가져와 실행하고 결과를 저장하는 과정은 어떻게 진행되나요? | JVM 바이트코드 명령어 집합이지 CPU 명령어 사이클이 아님 |
| 11 | 컴퓨터 구조·시스템 기초 | 레지스터와 주기억장치의 역할과 접근 비용은 어떻게 다른가요? | JVM 런타임 영역 — 하드웨어 레지스터·메모리 접근 비용 없음 |
| 16 | 데이터베이스·SQL | 정규화는 어떤 데이터 이상을 줄이며 반정규화는 언제 고려하나요? | 제약 조건 문서 — 정규화·반정규화 없음 |
| 19 | 자료구조·알고리즘 | 시간 복잡도와 공간 복잡도는 무엇이며 Big-O 표기법을 어떻게 해석하나요? | Arrays/Collections API — Big-O 개념 정의 없음 |
| 26 | Java·JVM | SOLID 원칙을 실제 서비스 객체 설계에 어떻게 적용할 수 있나요? | Spring Bean 문서 — SOLID 없음 |
| 38 | 컴퓨터 구조·시스템 기초 | 메모리 계층 구조는 왜 필요하며 캐시가 성능에 어떤 영향을 주나요? | MemoryMXBean(JVM 힙 모니터링, 깨진 URL) — 메모리 계층·CPU 캐시 없음 |
| 56 | 컴퓨터 구조·시스템 기초 | 캐시 미스가 발생하면 CPU 성능에 어떤 영향이 있나요? | MemoryMXBean(깨진 URL) — CPU 캐시 미스 없음 |
| 65 | 컴퓨터 구조·시스템 기초 | 명령어 파이프라인은 처리량을 어떻게 높이고 어떤 제약이 있나요? | JVM 명령어 집합 — CPU 파이프라인 없음 |
| 74 | 컴퓨터 구조·시스템 기초 | 분기 예측이 성능에 미치는 영향은 무엇인가요? | JVM 명령어 집합 — 분기 예측 없음 |
| 161 | 테스트·디버깅·성능 최적화 | 부하 테스트에서 동시 사용자와 초당 요청 수는 어떻게 다른가요? | CloudWatch 소개 — 부하 테스트 개념 없음 |
| 183 | 분산 시스템·신뢰성 | Partial Failure가 발생하면 요청 성공 여부를 왜 확신하기 어려운가요? | SQS 소개 — Partial Failure 없음 |
| 187 | Observability·운영 | 애플리케이션 로그에는 어떤 정보를 남기고 무엇은 숨겨야 하나요? | Docker 로깅 드라이버 — 로그에 남길/숨길 정보 기준 없음 |
| 189 | 클라우드·인프라 | 가상화와 Hypervisor는 컴퓨팅 자원을 어떻게 공유하게 하나요? | EC2 인스턴스 타입 — 가상화·하이퍼바이저 원리 없음 |
| 203 | 분산 시스템·신뢰성 | CAP 정리는 분산 데이터 시스템 설계에 어떤 제약을 설명하나요? | DynamoDB 소개 — CAP 정리 없음 |
| 207 | Observability·운영 | Latency·Traffic·Errors·Saturation은 시스템 상태를 어떻게 나타내나요? | CloudWatch 소개 — Golden Signals 없음 |
| 212 | Observability·운영 | RED Method와 USE Method는 관측 대상을 어떻게 다르게 보나요? | CloudWatch 소개 — RED/USE 방법론 없음 |
| 257 | 자료구조·알고리즘 | 그래프를 인접 리스트와 인접 행렬로 표현할 때 어떤 차이가 있나요? | List/Map API — 그래프 표현 없음 |
| 266 | 자료구조·알고리즘 | 최단 경로 탐색에서 가중치 조건에 따라 알고리즘을 어떻게 선택하나요? | PriorityQueue — 최단 경로 알고리즘 없음 |
| 267 | 컴퓨터 구조·시스템 기초 | 페이지 캐시와 사용자 공간 버퍼는 어떤 차이가 있나요? | MappedByteBuffer — 커널 페이지 캐시 설명 없음 |
| 285 | Spring·JPA | JPA 영속성 컨텍스트와 1차 캐시는 어떤 역할을 하나요? | Spring ORM/JPA 통합 문서 — 영속성 컨텍스트·1차 캐시 상세 없음 |
| 290 | Spring·JPA | JPA 변경 감지(Dirty Checking)는 언제 SQL을 생성하나요? | Spring ORM/JPA 통합 문서 — Dirty Checking 없음 |
| 295 | Spring·JPA | Flush와 Commit은 어떻게 다르며 SQL 실행 시점에 영향을 주나요? | Spring ORM/JPA 통합 문서 — Flush 시점 상세 없음 |
| 300 | Spring·JPA | 지연 로딩과 즉시 로딩은 어떤 성능 차이가 있나요? | Spring ORM/JPA 통합 문서 — 지연/즉시 로딩 없음 |
| 305 | Spring·JPA | N+1 문제가 발생하는 원인과 해결 방법은 무엇인가요? | Spring ORM/JPA 통합 문서 — N+1 없음 |
| 310 | 시스템 설계·아키텍처 | 초당 요청 수와 데이터 크기로 대략적인 용량을 어떻게 추정하나요? | EC2 Auto Scaling — 용량 추정 방법 없음 |
| 312 | 시스템 설계·아키텍처 | 계층형 아키텍처와 헥사고날 아키텍처는 의존성을 어떻게 관리하나요? | Spring Bean 문서 — 계층형/헥사고날 없음 |
| 331 | CI/CD·IaC·배포 | 데이터베이스 마이그레이션은 배포 순서에 어떤 제약을 만드나요? | 제약 조건 문서 — 마이그레이션·배포 순서 없음 |
| 336 | CI/CD·IaC·배포 | 확장·축소 단계에서 구버전과 신버전 DB 호환성을 어떻게 유지하나요? | 제약 조건 문서 — Expand/Contract 없음 |
| 346 | CI/CD·IaC·배포 | GitOps는 선언적 배포와 상태 동기화를 어떻게 결합하나요? | Deployment 문서 — GitOps 없음 |
| 368 | 자료구조·알고리즘 | 동적 계획법은 중복 부분 문제를 어떻게 제거하나요? | Map API — 동적 계획법 없음 |
| 387 | Spring·JPA | Fetch Join과 DTO Projection은 언제 선택하나요? | Spring ORM/JPA 통합 문서 — Fetch Join/DTO Projection 없음 |

**도메인 추가 후보 (검토용, 아직 검증하지 않음):**
- JPA 내부 동작(285·290·295·300·305·387·392): Hibernate ORM 공식 문서(`docs.jboss.org`), Jakarta Persistence 명세(`jakarta.ee`)
- 컴퓨터 구조(3·11·38·56·65·74): 대학 강의 자료나 공개 교재. 공급사 매뉴얼(Intel/Arm)은 면접 수준에 비해 너무 깊습니다.
- 알고리즘(19·257·266·368): 공개 교재 도메인. 또는 질문을 Java 컬렉션 관점으로 바꾸기
- 관측성·SRE(207·212, 🟡 222·227): Google SRE Book(`sre.google`)
- 보안(187, 🟡 286·388): OWASP Cheat Sheet(`cheatsheetseries.owasp.org`)
- 설계 원칙(26·312): 신뢰할 공식 출처가 마땅치 않아, 질문을 바꾸거나 빼는 쪽을 권합니다.

## 🟡 약함 (P1)

| # | 카테고리 | 질문 | 메모 | 보강 후보 |
|---|---|---|---|---|
| 13 | Linux·시스템 프로그래밍 | PID와 프로세스의 부모-자식 관계는 어떻게 관리되나요? | ProcessHandle은 Java 관점; Linux PID/부모-자식은 부분적 | https://man7.org/linux/man-pages/man2/fork.2.html<br>https://man7.org/linux/man-pages/man2/wait.2.html |
| 20 | 컴퓨터 구조·시스템 기초 | 프로그램 카운터와 스택 프레임은 실행 흐름을 어떻게 나타내나요? | JVM의 pc/프레임은 비유로만 유효; 카테고리는 CPU | — |
| 23 | 컴퓨터 네트워크 | 서브넷 마스크와 CIDR은 주소 범위를 어떻게 표현하나요? | AWS VPC 한정(깨진 URL); CIDR 표준 아님 | https://www.rfc-editor.org/rfc/rfc4632.html |
| 29 | 컴퓨터 구조·시스템 기초 | 기계어와 바이트코드는 무엇이 다르며 JVM에서 어떻게 실행되나요? | JVMS 2장은 바이트코드 쪽만 다룸 | — |
| 31 | Linux·시스템 프로그래밍 | 표준 입력·표준 출력·표준 에러는 어떻게 구분되나요? | ProcessBuilder 스트림 위주 | https://man7.org/linux/man-pages/man3/stdin.3.html |
| 32 | 컴퓨터 네트워크 | 라우터는 목적지 IP를 보고 다음 경로를 어떻게 선택하나요? | AWS 라우트 테이블 한정 | https://www.rfc-editor.org/rfc/rfc1812.html |
| 41 | 컴퓨터 네트워크 | ARP는 같은 네트워크에서 어떤 문제를 해결하나요? | RFC 1122는 ARP를 간접 언급 | https://www.rfc-editor.org/rfc/rfc826.html |
| 58 | Linux·시스템 프로그래밍 | 파일 권한과 사용자·그룹은 어떤 보안 경계를 제공하나요? | Java PosixFilePermissions — 보안 경계 설명 약함 | https://man7.org/linux/man-pages/man7/credentials.7.html |
| 70 | 데이터베이스·SQL | 트랜잭션의 ACID는 어떤 특성을 의미하나요? | 격리 수준 페이지는 ACID 중 I만 다룸 | https://www.postgresql.org/docs/17/tutorial-transactions.html |
| 75 | 운영체제·동시성 | 임계 구역과 상호 배제는 무엇이며 왜 필요한가요? | Lock API는 개념 설명 약함 | https://pages.cs.wisc.edu/~remzi/OSTEP/threads-locks.pdf |
| 76 | Linux·시스템 프로그래밍 | Pipe와 Redirection을 활용하면 프로세스 간 데이터를 어떻게 전달할 수 있나요? | ProcessBuilder 리다이렉트 위주 | https://man7.org/linux/man-pages/man7/pipe.7.html |
| 80 | Java·JVM | JVM의 클래스 로딩과 초기화는 어떤 순서로 이루어지나요? | 클래스 로딩은 JVMS 2장이 아니라 5장 | https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-5.html |
| 83 | 컴퓨터 구조·시스템 기초 | 멀티코어와 멀티스레딩은 어떤 차이가 있나요? | Thread + EC2 인스턴스 타입 조합이 간접적 | — |
| 85 | Linux·시스템 프로그래밍 | 환경변수와 실행 인자는 서버 설정에 어떻게 활용되나요? | ProcessBuilder.environment 위주 | https://man7.org/linux/man-pages/man7/environ.7.html |
| 89 | Java·JVM | JVM Heap·Stack·Metaspace는 각각 어떤 용도로 사용되나요? | JVMS에는 Metaspace(HotSpot 구현) 없음 | — |
| 92 | 컴퓨터 구조·시스템 기초 | CPU-bound와 I/O-bound 작업은 어떤 실행 특성을 가지나요? | ThreadPoolExecutor로 CPU/I/O bound를 간접 설명 | — |
| 93 | 운영체제·동시성 | Deadlock의 발생 조건은 무엇이며 어떻게 예방하나요? | DB 락 + Lock API; Coffman 조건 없음 | https://pages.cs.wisc.edu/~remzi/OSTEP/threads-bugs.pdf |
| 102 | 운영체제·동시성 | 동기화와 메모리 가시성 문제는 왜 별개로 고려해야 하나요? | atomic 패키지 — 가시성 규칙은 JMM | https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/package-summary.html<br>https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html |
| 118 | 백엔드·API 설계 | REST에서 리소스 중심 URI는 어떻게 설계하나요? | RFC 9110에 REST·URI 설계 없음 | https://www.rfc-editor.org/rfc/rfc3986.html |
| 122 | 캐시·메시징·비동기 처리 | 캐시는 왜 성능을 개선하며 어떤 데이터에 적합한가요? | Redis 데이터 타입 목록 — 캐시 적합성 설명 약함 | — |
| 126 | 테스트·디버깅·성능 최적화 | 테스트 더블의 Stub·Mock·Fake는 어떤 목적으로 사용하나요? | Spring 테스트 개요 — Stub/Mock/Fake 구분 약함 | — |
| 127 | 캐시·메시징·비동기 처리 | Cache-Aside 패턴은 조회 및 갱신 시 어떻게 동작하나요? | Redis 데이터 타입 목록 — Cache-Aside 없음 | — |
| 131 | 테스트·디버깅·성능 최적화 | 테스트가 외부 상태에 의존하면 왜 불안정해지나요? | Spring 테스트 개요 — flaky 원인 설명 약함 | — |
| 138 | 백엔드·API 설계 | 요청 DTO와 도메인 모델을 분리하는 이유는 무엇인가요? | Spring MVC 개요 — DTO 분리 근거 약함 | — |
| 141 | 테스트·디버깅·성능 최적화 | Testcontainers로 실제 DB와 테스트하는 장점은 무엇인가요? | Testcontainers 공식 문서 도메인 미허용 | — |
| 142 | 캐시·메시징·비동기 처리 | Cache Invalidation이 어려운 이유와 해결 전략은 무엇인가요? | EXPIRE 명령 — 무효화 전략 일부만 | — |
| 143 | 백엔드·API 설계 | API 버전 변경은 하위 호환성에 어떤 영향을 주나요? | RFC 9110에 API 버저닝 없음 | — |
| 146 | 테스트·디버깅·성능 최적화 | 테스트 피라미드는 테스트 비용과 피드백 속도를 어떻게 균형 잡나요? | Spring 테스트 개요 — 테스트 피라미드 없음 | — |
| 147 | 캐시·메시징·비동기 처리 | Cache Stampede는 왜 발생하며 어떻게 완화하나요? | 분산 락 페이지 — Stampede 직접 설명 없음 | — |
| 148 | 백엔드·API 설계 | Offset과 Cursor Pagination은 성능 및 일관성 측면에서 어떻게 다른가요? | EXPLAIN 문서보다 LIMIT/OFFSET 문서가 직접적 | https://www.postgresql.org/docs/17/queries-limit.html |
| 153 | 백엔드·API 설계 | 멱등성 키를 사용해 중복 요청을 어떻게 방지하나요? | Idempotency-Key 헤더 초안이 더 직접적 | https://datatracker.ietf.org/doc/draft-ietf-httpapi-idempotency-key-header/ |
| 156 | 테스트·디버깅·성능 최적화 | 동시성 버그를 재현하는 테스트는 어떻게 설계하나요? | Lock API + 테스트 개요 — 재현 기법 약함 | — |
| 157 | 캐시·메시징·비동기 처리 | 메모리 캐시와 Redis 같은 외부 캐시는 어떤 차이가 있나요? | Redis 데이터 타입 목록 — 로컬 캐시 비교 없음 | — |
| 163 | 백엔드·API 설계 | 서버·프록시·클라이언트 Timeout을 각각 어떻게 설정하나요? | RFC 9110에 타임아웃 설정 지침 거의 없음 | — |
| 166 | 테스트·디버깅·성능 최적화 | Throughput·Latency·Error Rate를 함께 봐야 하는 이유는 무엇인가요? | CloudWatch 소개 랜딩 페이지 | https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/cloudwatch_concepts.html |
| 171 | 테스트·디버깅·성능 최적화 | p95와 p99 응답 시간이 평균보다 유용한 상황은 언제인가요? | CloudWatch 소개 — 백분위 개념은 concepts 페이지 | https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/cloudwatch_concepts.html |
| 175 | 인증·애플리케이션 보안 | SQL Injection은 어떻게 발생하고 Parameter Binding은 왜 필요한가요? | SQL 튜토리얼 — 파라미터 바인딩 없음 | https://www.postgresql.org/docs/17/sql-prepare.html |
| 178 | 분산 시스템·신뢰성 | 단일 서버와 분산 시스템에서 실패의 형태는 어떻게 다른가요? | Well-Architected 랜딩(깨진 URL) | https://docs.aws.amazon.com/wellarchitected/latest/framework/reliability.html |
| 179 | 클라우드·인프라 | 클라우드 컴퓨팅은 자체 서버 운영과 어떤 차이가 있나요? | EC2 개념 — 온프레미스 비교 약함 | https://docs.aws.amazon.com/whitepapers/latest/aws-overview/types-of-cloud-computing.html |
| 182 | Observability·운영 | Monitoring과 Observability는 각각 어떤 질문에 답하나요? | CloudWatch 소개 — Observability 구분 없음 | — |
| 185 | CI/CD·IaC·배포 | Pull Request 기반 검증 파이프라인은 어떤 실패를 조기에 찾나요? | Docker 빌드 가이드 — PR 검증 일반론 약함 | — |
| 188 | 분산 시스템·신뢰성 | 수평 확장은 어떤 문제를 해결하고 새로운 복잡성을 무엇을 만드나요? | Auto Scaling 소개 — 새 복잡성 설명 약함 | — |
| 190 | CI/CD·IaC·배포 | 빌드 아티팩트의 불변성은 재현 가능한 배포에 왜 중요한가요? | Registry 페이지(깨진 URL, 컨테이너 페이지로 이동) | https://docs.docker.com/docker-hub/repos/ |
| 192 | Observability·운영 | Metric과 Log는 장애 분석에서 어떤 역할을 나누나요? | CloudWatch·Docker 로깅 랜딩 | — |
| 198 | 분산 시스템·신뢰성 | Strong Consistency와 Eventual Consistency는 어떤 요구사항에서 선택하나요? | DynamoDB 소개 — 읽기 일관성은 별도 페이지 | https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/HowItWorks.ReadConsistency.html |
| 208 | 분산 시스템·신뢰성 | 네트워크 분할이 발생하면 읽기·쓰기 정책을 어떻게 결정해야 하나요? | PostgreSQL HA — 분할 시 정책 판단 약함 | — |
| 210 | CI/CD·IaC·배포 | CI에서 테스트를 단위·통합·보안 검증으로 어떻게 분리하나요? | 테스트 개요 + Docker 빌드 — 보안 검증 없음 | — |
| 217 | Observability·운영 | p95·p99 지연 시간은 사용자 경험을 어떻게 나타내나요? | CloudWatch 소개 — 171번과 중복 | https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/cloudwatch_concepts.html |
| 222 | Observability·운영 | SLI와 SLO는 어떻게 다르며 목표를 어떻게 설정하나요? | Reliability 랜딩(깨진 URL) — SLI/SLO 정의 약함 | — |
| 225 | CI/CD·IaC·배포 | 선언적 설정과 명령형 변경은 상태 관리에서 어떤 차이가 있나요? | CloudFormation 소개 — 선언형/명령형 비교 약함 | https://kubernetes.io/docs/concepts/overview/working-with-objects/object-management/ |
| 227 | Observability·운영 | Error Budget은 서비스 개선과 안정성 의사결정에 어떻게 활용하나요? | Reliability 랜딩(깨진 URL) — Error Budget 없음 | — |
| 230 | CI/CD·IaC·배포 | 인프라 변경 계획과 Drift Detection은 왜 필요한가요? | CloudFormation 소개 — Drift 전용 페이지가 직접적 | https://docs.aws.amazon.com/AWSCloudFormation/latest/UserGuide/using-cfn-stack-drift.html |
| 232 | Observability·운영 | 알림 임계값이 너무 민감하거나 둔감하면 어떤 문제가 생기나요? | CloudWatch 소개 — 알람 페이지가 직접적 | https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/CloudWatch_Alarms.html |
| 233 | 분산 시스템·신뢰성 | Circuit Breaker는 어떤 장애 전파를 막는 데 유용한가요? | Reliability 랜딩(깨진 URL) | https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/circuit-breaker.html |
| 237 | Observability·운영 | CPU·메모리·디스크·네트워크 지표를 조합해 포화를 어떻게 판단하나요? | K8s 메트릭 파이프라인 — 포화 판단 기준 약함 | — |
| 238 | 분산 시스템·신뢰성 | Bulkhead 패턴은 시스템의 어떤 자원을 분리하나요? | Reliability 랜딩(깨진 URL) — Bulkhead 직접 설명 약함 | — |
| 240 | CI/CD·IaC·배포 | Blue-Green 배포는 어떤 장점과 비용을 가지나요? | CodeDeploy 소개 — Blue-Green 비용 약함 | — |
| 242 | Observability·운영 | Spring Boot 앱의 Health Check와 비즈니스 지표는 어떻게 구분하나요? | Probe 문서 — 비즈니스 지표 없음 | — |
| 243 | 분산 시스템·신뢰성 | Idempotency는 네트워크 재시도와 어떻게 연결되나요? | RFC 9110 + 제약 조건 — 재시도 연결 약함 | https://datatracker.ietf.org/doc/draft-ietf-httpapi-idempotency-key-header/ |
| 247 | Observability·운영 | 로그 집계 시스템은 수집 지연·유실·보존을 어떻게 다뤄야 하나요? | Docker 로깅 드라이버 — 집계·보존 설계 약함 | — |
| 248 | 자료구조·알고리즘 | BFS와 DFS는 탐색 순서와 메모리 사용량이 어떻게 다른가요? | Deque API — BFS/DFS 메모리 비교 없음 | — |
| 255 | Java·JVM | Java Memory Model의 happens-before는 무엇인가요? | Thread API — happens-before 정의는 JLS 17장 | https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html |
| 260 | Linux·시스템 프로그래밍 | 메모리 부족과 OOM 종료는 어떻게 구별하고 조사하나요? | Docker 리소스 제한 — 컨테이너 OOM 한정 | — |
| 261 | 컴퓨터 네트워크 | NAT와 포트 변환은 사설망 통신에 어떻게 활용되나요? | AWS NAT Gateway 한정 | https://www.rfc-editor.org/rfc/rfc3022.html |
| 264 | Java·JVM | volatile과 synchronized는 어떤 보장을 제공하나요? | Thread/atomic — volatile·synchronized 보장은 JLS 17장 | https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html |
| 269 | Linux·시스템 프로그래밍 | 열린 파일과 네트워크 연결이 계속 증가하면 무엇을 의심해야 하나요? | Files/SocketChannel — 누수 진단 약함 | https://man7.org/linux/man-pages/man2/getrlimit.2.html |
| 271 | HTTP·웹 인프라 | CDN 캐시는 원본 서버의 부하와 응답 지연을 어떻게 줄이나요? | RFC 9111 — CDN 특화 내용 없음 | — |
| 272 | 데이터베이스·SQL | Offset Pagination이 깊어질 때 어떤 성능 문제가 나타나나요? | EXPLAIN보다 LIMIT/OFFSET 문서가 직접적 | https://www.postgresql.org/docs/17/queries-limit.html |
| 274 | Docker·컨테이너 | Healthcheck와 Restart Policy는 서로 어떤 문제를 해결하나요? | Dockerfile 레퍼런스 — 재시작 정책은 별도 페이지 | https://docs.docker.com/engine/containers/start-containers-automatically/ |
| 275 | 자료구조·알고리즘 | 재귀 호출의 장단점과 깊은 재귀에서 발생하는 문제는 무엇인가요? | JVMS — StackOverflowError만 간접 언급 | — |
| 284 | 백엔드·API 설계 | 동기 API와 비동기 작업 요청은 어떤 요구사항에서 선택하나요? | SQS + MVC 개요 — 선택 기준 약함 | — |
| 286 | 인증·애플리케이션 보안 | IDOR/BOLA는 어떤 인가 검증 누락에서 발생하나요? | HTTP 요청 인가 — 객체 단위 인가(IDOR) 직접 설명 없음 | — |
| 289 | 백엔드·API 설계 | REST와 gRPC를 비교할 때 어떤 통신 특성을 고려하나요? | HTTP/2 RFC — gRPC 공식 문서 도메인 미허용 | — |
| 294 | 백엔드·API 설계 | 파일 업로드 API의 크기·타임아웃·스토리지 한계를 어떻게 설계하나요? | S3 + MVC 개요 — 업로드 한계 설계 약함 | — |
| 296 | 인증·애플리케이션 보안 | 비밀번호 저장 시 단순 해시 대신 적절한 Password Hashing이 필요한 이유는 무엇인가요? | 인증 개요 — 비밀번호 저장 페이지가 직접적 | https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html |
| 301 | 인증·애플리케이션 보안 | 최소 권한 원칙을 DB·클라우드 IAM에 어떻게 적용하나요? | IAM만 — DB 권한 없음 | https://www.postgresql.org/docs/17/ddl-priv.html |
| 306 | 인증·애플리케이션 보안 | API Key와 Secret을 코드·이미지·로그에 넣으면 왜 위험한가요? | K8s Secret — 코드·이미지·로그 유출 경로 약함 | — |
| 307 | 테스트·디버깅·성능 최적화 | 캐시 도입 전후 성능을 어떤 지표로 비교해야 하나요? | eviction + CloudWatch — 비교 지표 약함 | — |
| 309 | 시스템 설계·아키텍처 | 시스템 설계 면접에서 기능 요구사항과 비기능 요구사항을 어떻게 구분하나요? | Well-Architected 랜딩(깨진 URL) | — |
| 311 | 시스템 설계·아키텍처 | Monolith와 Microservices를 선택할 때 어떤 제약을 고려하나요? | Well-Architected 랜딩(깨진 URL) — 모놀리스/MSA 없음 | — |
| 315 | 시스템 설계·아키텍처 | URL Shortener의 고유 키 생성·중복·리다이렉트를 어떻게 설계하나요? | RFC 9110 + 제약 조건 — 키 생성 설계 약함 | — |
| 316 | 시스템 설계·아키텍처 | 알림 시스템에서 요청 수락과 실제 발송을 분리하는 이유는 무엇인가요? | SQS 소개 — 알림 시스템 설계 약함 | — |
| 319 | 시스템 설계·아키텍처 | 채팅 서비스의 연결 유지와 메시지 저장 구조는 어떻게 선택하나요? | WebSocket + SQS — 메시지 저장 구조 약함 | — |
| 320 | 시스템 설계·아키텍처 | API Rate Limiter에서 사용자별 사용량을 어떻게 측정하고 제한하나요? | Sorted Set + 429 — 알고리즘(토큰 버킷 등) 없음 | — |
| 321 | 시스템 설계·아키텍처 | 뉴스 피드 시스템에서 Fan-out 전략은 어떤 트레이드오프를 가지나요? | SQS + Sorted Set — Fan-out 트레이드오프 약함 | — |
| 322 | 시스템 설계·아키텍처 | 검색 서비스의 인덱스와 원본 데이터는 어떻게 동기화하나요? | PG 인덱스 + SQS — 검색 엔진 동기화 약함 | — |
| 323 | 시스템 설계·아키텍처 | 분산 환경에서 주문과 결제의 정합성을 어떻게 유지하나요? | 격리 수준 + SQS — 분산 정합성 약함 | https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/saga-orchestration.html |
| 324 | 시스템 설계·아키텍처 | 데이터베이스를 샤딩할 때 샤드 키를 어떻게 선택하나요? | PG 파티셔닝은 샤딩이 아님 | — |
| 325 | 시스템 설계·아키텍처 | 리전 간 서비스 운영에서 지연과 일관성을 어떻게 고려하나요? | Reliability 랜딩(깨진 URL) | — |
| 326 | 시스템 설계·아키텍처 | 가용성과 비용이 충돌할 때 어떤 기준으로 구성을 선택하나요? | Well-Architected 랜딩(깨진 URL) | — |
| 327 | 시스템 설계·아키텍처 | 장애 대응 가능한 서비스의 Timeout·Retry·Circuit Breaker를 어떻게 조합하나요? | Reliability 랜딩(깨진 URL) | https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/circuit-breaker.html<br>https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/retry-backoff.html |
| 328 | 시스템 설계·아키텍처 | 시스템 설계안을 설명할 때 병목·트레이드오프·운영 검증 계획을 어떻게 제시하나요? | Well-Architected 랜딩(깨진 URL) + CloudWatch | — |
| 330 | 클라우드·인프라 | Object Storage와 Block Storage는 어떤 데이터 특성에 적합한가요? | S3만 — Block Storage(EBS) 없음 | https://docs.aws.amazon.com/ebs/latest/userguide/what-is-ebs.html |
| 333 | Observability·운영 | 운영 장애 발생 시 영향 범위와 원인을 어떤 순서로 확인하나요? | K8s 디버그 — 일반 장애 대응 순서 약함 | — |
| 338 | Observability·운영 | Incident Response에서 완화·복구·사후 분석은 어떻게 구분하나요? | Reliability 랜딩(깨진 URL) — 사후 분석 약함 | — |
| 344 | 분산 시스템·신뢰성 | 장애 격리와 Graceful Degradation은 사용자 경험에 어떤 영향을 주나요? | Reliability 랜딩(깨진 URL) | — |
| 345 | 클라우드·인프라 | DNS 라우팅과 로드 밸런서 헬스 체크를 어떻게 연결하나요? | ELB 소개 — DNS 페일오버는 Route 53 | https://docs.aws.amazon.com/Route53/latest/DeveloperGuide/dns-failover.html |
| 348 | Observability·운영 | RTO와 RPO는 복구 계획에 어떻게 반영하나요? | Reliability 랜딩(깨진 URL) — 355·383번과 중복 | — |
| 350 | 클라우드·인프라 | Cloud Cost를 평가할 때 컴퓨팅 외에 어떤 비용을 고려하나요? | Well-Architected 랜딩(깨진 URL) | — |
| 351 | CI/CD·IaC·배포 | 서플라이체인 공격을 줄이려면 빌드·의존성·이미지에서 무엇을 검증해야 하나요? | Docker 보안 — 공급망 검증 약함 | — |
| 353 | Observability·운영 | Capacity Planning은 지표 추세와 트래픽 예측을 어떻게 사용하나요? | CloudWatch 소개 — 용량 계획 약함 | — |
| 354 | 분산 시스템·신뢰성 | 주문·결제·이메일처럼 서로 다른 작업의 일관성을 어떻게 설계하나요? | 격리 수준 + SQS — 323번과 유사 | — |
| 355 | 클라우드·인프라 | 백업과 재해 복구 계획에서 RTO·RPO를 어떻게 정하나요? | Reliability 랜딩(깨진 URL) — 348번과 중복 | — |
| 357 | Kubernetes | Kubernetes 운영에서 Helm·리소스 선언·롤백을 어떻게 관리하나요? | Helm 공식 문서 도메인 미허용 | — |
| 358 | Observability·운영 | 배포 후 이상 징후가 발생했을 때 롤백 여부를 어떻게 판단하나요? | CloudWatch + Deployment — 롤백 판단 기준 약함 | — |
| 359 | 자료구조·알고리즘 | 분할 정복은 문제를 어떻게 나누며 정렬·검색에 어떻게 적용하나요? | Arrays API — 분할 정복 개념 약함 | — |
| 360 | 컴퓨터 구조·시스템 기초 | 서버의 CPU 사용률이 낮아도 응답이 느릴 수 있는 이유는 무엇인가요? | ThreadPoolExecutor + PG 모니터링 — 간접적 | — |
| 361 | 운영체제·동시성 | 기아 상태(Starvation)와 공정성(Fairness)은 어떤 관계인가요? | Lock 인터페이스 — 공정성은 ReentrantLock 문서 | https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/ReentrantLock.html |
| 362 | Linux·시스템 프로그래밍 | 프로세스의 종료 코드와 Health Check는 서비스 관리에 어떻게 활용되나요? | Dockerfile 레퍼런스 — 종료 코드 일반론 약함 | https://man7.org/linux/man-pages/man2/wait.2.html |
| 363 | 컴퓨터 네트워크 | 패킷 손실과 높은 지연 중 API가 느려지는 원인을 어떻게 구분하나요? | RTO RFC — 진단 방법 약함 | — |
| 369 | 컴퓨터 구조·시스템 기초 | CPU 프로파일링과 실행 경로 관찰로 병목을 어떻게 찾나요? | JFR JEP — CPU 아키텍처 카테고리와 어긋남 | — |
| 372 | 컴퓨터 네트워크 | L4 로드 밸런싱과 연결 분산은 어떤 관계인가요? | ELB 소개 — 연결 분산 원리 약함 | — |
| 373 | HTTP·웹 인프라 | 클라이언트·프록시·애플리케이션 타임아웃은 어떻게 조정해야 하나요? | RFC 9110 — 163번과 중복, 타임아웃 지침 없음 | — |
| 378 | 컴퓨터 구조·시스템 기초 | 하드웨어 사양을 늘리기 전에 병목의 종류를 어떻게 구분하나요? | CloudWatch + 인스턴스 타입 — 병목 분류 약함 | — |
| 379 | 운영체제·동시성 | 동시성이 높은 서버에서 스레드 수를 무작정 늘리면 왜 문제가 되나요? | ThreadPoolExecutor — 스레드 과다 비용 간접적 | https://pages.cs.wisc.edu/~remzi/OSTEP/cpu-mechanisms.pdf |
| 380 | Linux·시스템 프로그래밍 | 운영 서버에서 로그·메트릭·프로세스 정보를 조합해 장애 원인을 찾는 방법은 무엇인가요? | CloudWatch + PG 모니터링 — Linux 도구 없음 | https://man7.org/linux/man-pages/man5/proc.5.html |
| 388 | 인증·애플리케이션 보안 | Rate Limit과 계정 잠금 정책은 인증 공격을 어떻게 완화하나요? | RFC 6585(429)만 — 계정 잠금 없음 | — |
| 389 | 테스트·디버깅·성능 최적화 | 외부 API가 느려질 때 네트워크와 애플리케이션 병목을 어떻게 분리하나요? | RTO RFC + CloudWatch — 간접적 | — |
| 390 | 캐시·메시징·비동기 처리 | 백그라운드 작업에서 재시도·중단·중복 실행을 어떻게 설계하나요? | SQS + 제약 조건 — 작업 재시도·중단 설계 약함 | — |
| 392 | Spring·JPA | OSIV를 켜거나 끌 때 어떤 장단점이 있나요? | Spring ORM 문서 — OSIV 상세 약함 | — |
| 394 | 테스트·디버깅·성능 최적화 | 성능 개선 실험에서 기준선과 부하 조건을 일정하게 유지해야 하는 이유는 무엇인가요? | CloudWatch 소개 — 실험 설계 없음 | — |
| 395 | 캐시·메시징·비동기 처리 | Batch Processing은 실시간 처리와 어떤 지연·비용 트레이드오프가 있나요? | SQS 소개 — 배치 처리 트레이드오프 약함 | — |
| 396 | 백엔드·API 설계 | 신규 API를 운영에 공개하기 전 어떤 보안·성능·호환성 점검이 필요한가요? | 인가 + RFC 9110 — 공개 전 점검 항목 약함 | — |
| 397 | Spring·JPA | Spring Boot 자동 설정 문제를 진단할 때 Bean 및 환경 설정을 어떻게 확인하나요? | Spring Bean 문서 — Boot 자동 설정은 별도 | https://docs.spring.io/spring-boot/reference/features/developing-auto-configuration.html |
| 399 | 테스트·디버깅·성능 최적화 | 운영 장애를 재현하고 회귀 테스트로 고정하는 과정은 어떻게 설계하나요? | 테스트 개요 + CloudWatch — 재현 과정 약함 | — |
| 400 | 캐시·메시징·비동기 처리 | 대량 이메일 발송 파이프라인에서 Rate Limit과 재시도를 어떻게 설계하나요? | DLQ + 429 — 이메일 발송 특화 내용 없음 | — |

## 중복·유사 질문 (P2)

| 토픽 | 주제 |
|---|---|
| 171, 217 | p95/p99 |
| 348, 355, 383 | RTO/RPO |
| 81, 200 | Multi-stage Build |
| 90, 205 | 빌드 캐시 |
| 21, 101 | 컨텍스트 스위칭 |
| 148, 272 | Offset Pagination |
| 163, 373 | 타임아웃 설정 |
| 364, 393 | X-Forwarded 신뢰 경계 |
| 97, 277 | 낙관적/비관적 락 |
| 259, 302, 379 | 스레드 풀 크기 |
| 366, 370 | 가상 스레드 |
| 98, 107, 287 | GC 지연 |
| 176, 369, 384 | JFR/CPU 프로파일링 |
| 263, 297, 391 | 커넥션 풀 고갈 |
| 233, 327 | Circuit Breaker |
| 153, 243 | 멱등성 키 |
| 323, 354 | 주문·결제 정합성 |
| 197, 202 | 분산 트레이싱 ID |
| 166, 207, 212 | RED/Golden Signals |
| 12, 110 | 모드 전환/트랩 |

## 재발 방지 제안

1. **임포트할 때 URL을 검사합니다.** `CurriculumImporter`(또는 별도 CI 작업)에서 모든 출처가 리다이렉트 없이 200을 주는지 확인합니다. 공식 문서 사이트는 경로를 자주 바꾸므로 주 1회 정기 실행을 권합니다.
2. **앞 토픽이 막히는 문제를 풉니다.** DEFERRED가 N회 반복된 토픽은 운영자 알림을 보내고 자동으로 건너뛰거나 보관하는 정책이 필요합니다.
3. **카테고리별 허용 출처 규칙을 둡니다.** 예를 들어 `운영체제·동시성`이나 `Linux` 토픽에 `docs.oracle.com/.../api/`만 출처로 있으면 경고합니다. 단순한 린트 규칙으로 충분합니다.
4. **중복을 정리합니다.** 겹치는 질문은 합치거나 관점을 분명히 나눕니다(개념 vs 운영 진단 등).

<details><summary>🟢 적합 판정 토픽 번호</summary>

1, 2, 6, 7, 8, 10, 14, 15, 24, 25, 27, 28, 33, 34, 35, 36, 37, 42, 43, 44, 45, 46, 50, 51, 52, 53, 54, 55, 59, 60, 61, 63, 64, 68, 69, 72, 73, 77, 78, 79, 81, 82, 84, 86, 87, 88, 90, 91, 95, 96, 97, 98, 99, 100, 103, 104, 105, 106, 107, 108, 109, 111, 113, 114, 115, 117, 119, 120, 121, 123, 124, 125, 128, 129, 130, 132, 133, 134, 135, 136, 137, 139, 140, 144, 145, 149, 150, 151, 152, 154, 158, 159, 160, 164, 165, 167, 168, 169, 172, 174, 176, 177, 181, 186, 191, 193, 194, 195, 196, 199, 200, 201, 204, 205, 206, 209, 211, 213, 214, 215, 216, 219, 220, 221, 224, 226, 229, 231, 234, 235, 236, 239, 241, 244, 245, 246, 249, 250, 252, 254, 256, 259, 262, 263, 265, 268, 270, 273, 276, 277, 278, 279, 280, 281, 282, 283, 287, 288, 292, 293, 297, 298, 299, 302, 303, 304, 308, 313, 314, 317, 318, 329, 332, 335, 337, 340, 341, 342, 343, 347, 349, 352, 356, 364, 365, 366, 367, 370, 374, 375, 376, 377, 381, 382, 383, 384, 385, 386, 391, 393, 398

</details>

## 반영 현황 (2026-12-03)

- **JSON 반영 완료, 토픽 71개:** 교체 후보가 있는 🔴 42개는 후보 URL로 바꿨고, 깨진 URL을 쓰던 토픽 32개는 현재 경로로 고쳤습니다(겹치는 3개 포함).
- 반영 후 고유 URL 205개를 다시 확인했습니다. 모두 허용 도메인이고, 리다이렉트 없이 200을 받습니다. 예외는 OSTEP PDF 10개로, 응답이 `application/pdf`라 웹 리서치 모드 전용입니다.
- **아직 🔴로 남은 31개:** 허용 도메인에 대체 자료가 없어 출처를 바꾸지 않았습니다. 38·56번은 깨진 URL의 모듈 경로만 고쳤고, 주제 불일치는 그대로입니다.
- 🟡 126개는 반영하지 않았습니다.
- **운영 DB에는 자동으로 반영되지 않습니다.** `CurriculumImporter`는 추가만 하고, 이미 있는 토픽의 출처가 다르면 예외를 던집니다. 게다가 `generation_sources.source_id`가 `topic_sources(id)`를 FK로 참조하므로, 생성을 시도한 적 있는 토픽의 기존 출처 행은 지울 수 없습니다. 이미 v1.2를 임포트한 DB라면 별도 마이그레이션이 필요합니다.

### 운영 DB 상태 (2026-12-03, 읽기 전용 조회)

- 토픽 400개가 모두 임포트되어 있습니다. 1~19번은 `GENERATED`, 20번은 `LLM_DAILY_LIMIT`로 대기 중(retry 2026-12-04 00:00 KST)입니다.
- 3번(CPU 명령어 사이클)은 **4사이클째에 생성에 성공**했습니다. 그 전에 DEFERRED가 3번 반복되며 하루씩 밀렸습니다. 4·5·14번도 2사이클이 걸렸습니다. 출처 불일치가 생성 지연으로 이어진다는 실제 근거입니다.
- 출처를 바꾼 토픽 71개 중 7개(#4, 5, 9, 10, 12, 17, 18)는 이미 생성·발송되어 운영 DB를 바꾸지 않습니다. 이 7개는 JSON과 DB의 출처가 서로 다릅니다.
- 나머지 64개는 [`source-fix-2026-12-03.sql`](source-fix-2026-12-03.sql)로 교체합니다. 대상 64개가 모두 안전 조건(Letter 없음, 처리 중 아님, generation_sources 참조 없음)을 만족하는지 읽기 전용으로 확인했습니다. 기존 행 71개를 지우고 새 행 82개를 넣습니다.
- 운영 앱 이미지는 `sha-db318b5`(PR #5)이고 Flyway 최신 버전은 V7입니다. main의 PR #6(V8, 시도별 호출 예산)은 아직 배포되지 않았습니다.
