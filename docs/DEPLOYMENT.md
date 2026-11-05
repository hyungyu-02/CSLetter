# 소규모 MVP 배포·복구

이 문서의 **홈서버 명령은 모두 사용자가 직접 실행**한다. Codex는 서버에 접속하지 않는다. 기존 Traefik/다른 서비스의 Compose·포트·볼륨을 변경하지 않는다. 실제 계정·DNS·외부 API·홈서버는 아직 검증하지 않았다.

## 1. 최초 준비

- 도메인: `https://csletter.hyungyu.dev`. DNS A/AAAA는 실제 홈서버 공개 주소와 일치해야 한다. IPv6가 없다면 잘못된 AAAA를 남기지 않는다.
- 기존 Traefik의 Docker network, HTTPS entrypoint, certificate resolver, **앱에서 연결 주소로 보이는 Traefik IP**를 사용자가 확인한다. 해당 IP가 재생성 때 바뀌면 신뢰 설정도 갱신한다. 임의로 기존 네트워크를 재구성하지 않는다.
- Resend Domains에 `csletter.hyungyu.dev` 등록 → 안내된 DNS 레코드를 DNS 관리 화면에 적용 → Verified 확인. 기존 루트 도메인 MX를 덮어쓰지 않는다. 이 작업은 발송 인증이며 `login@`/`letter@` 수신함을 만들어주지 않는다.
- API key와 Webhook secret은 사용자가 생성·보관한다. Webhook URL은 `https://csletter.hyungyu.dev/api/email/webhooks/resend`. sent/delivered/delivery_delayed/bounced/complained/failed/suppressed 이벤트를 설정한다. 추적 링크·열람 추적은 끈다.
- 발신자: `login@csletter.hyungyu.dev`, `letter@csletter.hyungyu.dev`. `MAIL_REPLY_TO`와 `SERVICE_CONTACT`는 **실제로 읽을 수 있는 본인 주소**, `SERVICE_OPERATOR`는 공개할 운영자 이름을 설정한다.
- OpenAI 프로젝트·모델·key는 사용자가 준비한다. Writer/Reviewer 모델은 구조화 출력 지원 모델로 직접 지정한다. 처음에는 provider disabled, 호출·Scheduler 모두 false로 둔다.
- `EMAIL_LINK_SECRET`은 사용자가 로컬 터미널의 `openssl rand -base64 32` 등으로 직접 생성한 32바이트 이상 Base64 값을 넣고 별도로 안전하게 백업한다. 재시작 때 바꾸면 기존 구독 정지 링크가 무효화된다. Secret을 채팅·Git·셸 history·전체 설정 출력에 남기지 않는다.
- 정책 페이지의 Resend 계약·국외 이전·연락처·7일 백업 보관을 실제 운영과 맞춘다. 문의 주소는 설정만으로 수신 가능 여부를 확인할 수 없으므로 직접 확인한다.

## 2. GitHub → GHCR

`.github/workflows/build.yml`은 GitHub-hosted Ubuntu에서 Java 21 전체 테스트/빌드를 수행한다. `verify` 성공 이후 main의 커밋만 GHCR에 `sha-전체커밋ID`로 게시한다. PR은 검증만 수행한다. amd64/arm64 이미지 지원, 테스트 선행 조건, 게시 권한 분리, 홈서버 수동 배포 방침을 유지한다. 홈서버 SSH·자동 배포·self-hosted runner는 없다.

### 중복 빌드 제거와 캐시

1. `verify`에서 기존 `clean build`를 실행한다. Gradle 의존성 캐시는 기존 `setup-gradle`을 그대로 사용한다.
2. 게시 대상인 main 실행에서 성공한 실행 JAR 하나만 `application-jar` artifact로 저장한다. 이미 압축된 JAR를 다시 압축하지 않으며, 파일이 없으면 실패한다. 7일 보관하고 같은 실행을 재검증할 때는 기존 artifact를 교체한다.
3. `publish`는 **같은 workflow 실행**의 artifact를 `.ci-artifacts/`에 받고 Docker의 `ci-runtime` target으로 패키징한다. Docker 안에서 Gradle 설치·의존성 다운로드·Java 컴파일을 다시 하지 않는다. artifact가 없거나 만료되면 실패하며 임의로 소스 재빌드로 대체하지 않는다. 만료된 실행은 verify를 포함해 다시 실행한다.
4. 실행용 JRE 단계는 기존대로 각 대상 플랫폼(amd64/arm64)을 따른다. 공통 runtime-base에서 UID 10001, 포트, HEALTHCHECK, ENTRYPOINT를 공유한다. QEMU는 대상 플랫폼의 OS 패키지 설치 등을 위해 유지한다.
5. Docker 레이어는 `gha` 캐시의 `csletter-runtime` scope에 저장·재사용한다. `mode=min`으로 실행 이미지에 필요한 레이어를 보관한다. 캐시 저장 실패는 이미지 게시 자체를 실패시키지 않는다. 캐시가 비어 있으면 정상 빌드를 수행한다.
6. 같은 PR의 새 커밋은 이전 실행을 취소한다. main은 실행 ID별로 다른 concurrency group을 사용하여 새 커밋이 기존 게시를 취소하지 않는다.

기본 `docker build .`는 마지막 `runtime` target을 사용하므로 기존 소스 기반 빌드를 유지한다. 이 경로의 JDK 단계는 `FROM --platform=$BUILDPLATFORM`으로 빌더의 실제 CPU에서 실행한다. `.ci-artifacts/`는 Git에서 제외하되 CI 이미지의 COPY를 위해 Docker context에서는 제외하지 않는다. 향후 CPU별 네이티브 라이브러리나 네이티브 실행 파일을 도입하면 공통 JAR 사용 가능 여부를 다시 확인한다.

### 변경 배경과 검증 범위 (2026-11-05)

제공된 CI 로그에서는 amd64의 Gradle 8.14.6 다운로드는 완료됐지만 arm64는 TLS 연결 중 `Broken pipe`로 실패했다. 에뮬레이션이 직접 원인인지는 확정하지 않았다. CI는 이제 해당 Docker/Gradle 다운로드 경로 자체를 사용하지 않는다. 모든 네트워크 장애의 해결을 보장하는 것은 아니며 Gradle 다운로드 URL·체크섬·TLS 검증은 변경하지 않았다.

로컬 Java 21의 `./gradlew --offline bootJar`는 성공(기존 출력 재사용)했다. `actionlint v1.7.12` 검사를 통과했고, artifact 이름·JAR 경로·게시 선행 조건·권한·Docker target 의존 관계를 정적으로 확인했다. 실행 JAR의 Spring Boot manifest와 클래스 포함도 확인했다. 로컬 Docker 데몬에 연결할 수 없어 변경 후 실제 이미지 빌드·JRE 설정 상속·멀티플랫폼 실행·artifact 전달·GHCR 게시·캐시 적중은 검증하지 못했다. JUnit 테스트도 이번 설정 변경에서 새로 실행하지 않았다. 빌드 시간 단축 수치는 측정하지 않았으며 이후 CI에서 실제 성공 여부와 소요 시간을 확인해야 한다.

사용자가 변경을 검토한 후 저장소에 반영하고 Actions → Build and publish 결과와 Packages 이미지를 확인한다. private GHCR이면 서버에서 read:packages 권한으로 로그인한다. 게시 태그 또는 digest를 `.env.production`의 `CSLETTER_IMAGE`로 고정한다. 로컬 검증 성공을 CI 게시나 운영 배포 완료로 간주하지 않는다.

## 3. 홈서버 최초 실행

프로젝트 전용 폴더에 `compose.prod.yaml`, `.env.production.example`, `curriculum/`만 준비하면 된다. 사용자 터미널에서:

```bash
cp .env.production.example .env.production
chmod 600 .env.production
# 편집기로 필수 값을 채운다. 기존 .env.production이 있으면 덮어쓰지 않는다.
```

예: `TRUSTED_PROXY_REGEX='172\.20\.0\.2'`처럼 **실제 확인한 단일 IP**를 입력한다. 이 주소는 예시이며 그대로 쓰지 않는다. `.*`나 전체 사설망을 허용하지 않는다. Traefik은 외부의 임의 Forwarded 헤더를 신뢰하지 않게 구성하고, 앞에 다른 프록시가 있다면 그 신뢰 경계를 별도로 확인한다. 앱/DB에는 host ports가 없으며 기존 Traefik만 HTTPS 진입점이다.

```bash
docker compose --env-file .env.production -f compose.prod.yaml config --quiet
docker compose --env-file .env.production -f compose.prod.yaml pull
docker compose --env-file .env.production -f compose.prod.yaml up -d --wait
curl --fail https://csletter.hyungyu.dev/actuator/health
```

| 명령 | 목적·기존 서비스 영향 | 정상 결과·확인 | 실패 시 복구 |
|---|---|---|---|
| config --quiet | 파일 검증, 변경 없음. 전체 config는 Secret을 출력하므로 쓰지 않음 | 종료 0 | 누락된 항목만 수정 |
| pull | CSLetter 이미지 다운로드, 기존 서비스 재시작 없음 | 지정 SHA 이미지 다운로드 | 태그/권한 확인, 기존 앱 유지 |
| up --wait | `csletter-prod`의 전용 앱·PG만 시작. 첫 V1~V6 또는 미적용 Migration 적용 | 두 서비스 healthy | CSLetter app만 stop, 원인 확인. 볼륨 삭제 금지 |
| curl | HTTPS/Health 확인, 변경 없음 | `{"status":"UP"}` | DNS·Traefik route·신뢰 IP·앱 상태 확인 |

운영 DB 포트는 공개하지 않는다. 앱은 UID 10001·읽기 전용 rootfs·/tmp tmpfs·cap_drop ALL·768MiB 제한이다. 로그는 서비스별 10MiB × 3개다. OS/Docker 데몬 재시작 후 `unless-stopped`로 복구하지만 실제 서버 재부팅 검증은 사용자가 한다. 세션은 메모리이므로 앱 교체 후 재로그인한다.

Traefik access log에서 인증/구독 정지 링크와 one-click **토큰 경로**, Cookie/Authorization 헤더, query를 기록하지 않도록 한다. 기존 Traefik 전역 설정 변경이 다른 서비스에 미칠 영향을 먼저 확인한다. 가장 단순한 방법은 CSLetter 라우터 access log 비활성화(지원 여부는 설치된 Traefik 버전에서 확인) 또는 해당 경로·필드 제외다. 기본 앱은 메일/토큰/payload를 로그하지 않는다.

## 4. 정식 커리큘럼 Import

정식 **v1.2, 20개 대분류·400개 질문**은 `curriculum/topics_v1.2_part1.json`~`topics_v1.2_part4.json`이다. ZIP 원본과 바이트 단위로 동일하며 파일별 100개·64KiB 이하로 기존 Importer를 그대로 사용한다. 질문·분류·UUID·순서·출처를 편집하지 않는다. `topics.example.json`은 개발 예시이며 함께 Import하지 않는다. 검토용 전체 400개 JSON은 100개/64KiB 제한을 초과하므로 사용하지 않는다. JSON은 이미지/JAR에 포함되지 않으며 해당 커밋의 `curriculum/`을 호스트에 준비해 읽기 전용으로 마운트한다.

**기존 예시를 이미 등록한 DB는 주의:** 정식 첫 2개는 예시와 UUID가 같지만 `category`가 `컴퓨터 구조·자료구조` → `자료구조·알고리즘`으로 다르므로 Importer가 변경을 거부한다. 아래 조회는 기존 CSLetter DB를 읽기만 한다. 충돌하면 중단하고 기존 이력에 맞는 별도 변경 판단이 필요하다. 정식 JSON 편집·UUID 재발급·운영 데이터 삭제로 우회하지 않는다.

```bash
docker compose --env-file .env.production -f compose.prod.yaml exec -T postgres \
  psql -U csletter -d csletter -c "SELECT id, category, sort_order FROM topics WHERE id IN ('10c51000-0000-4000-8000-000000000001', '10c51000-0000-4000-8000-000000000002') ORDER BY sort_order;"
```

조회 결과가 없으면 첫 등록, 정식 파일과 일치하면 재실행할 수 있다. 다른 기존 UUID의 sortOrder 충돌도 Import 오류로 거부한다. 먼저 §7 백업을 수행하고 예약 시각을 피한다. 아래는 **사용자만 직접 실행**한다. 프로젝트 폴더의 JSON 4개와 `.env.production`이 준비되어 있고 CSLetter PostgreSQL이 실행 중이어야 한다.

```bash
# CSLetter 앱만 중지한다. DB·다른 서비스는 유지한다.
docker compose --env-file .env.production -f compose.prod.yaml stop app

# 파일마다 성공해야 다음 파일로 진행한다. 실패하면 앱을 멈춘 채 원인을 확인한다.
for part in 1 2 3 4; do
  docker compose --env-file .env.production -f compose.prod.yaml run --rm --no-deps \
    -v "$PWD/curriculum:/import:ro" app \
    --server.port=0 --csletter.curriculum.import-file="/import/topics_v1.2_part${part}.json" \
    --csletter.scheduler.generation.enabled=false --csletter.scheduler.delivery.enabled=false \
    --csletter.scheduler.recovery.enabled=false --csletter.generation.calls-enabled=false || break
done

# 모두 성공한 뒤 원본 UUID·순서 범위의 등록 건수를 확인한다.
docker compose --env-file .env.production -f compose.prod.yaml exec -T postgres \
  psql -U csletter -d csletter -c 'SELECT count(*) AS topics, count(DISTINCT category) AS categories, min(sort_order), max(sort_order) FROM topics WHERE sort_order BETWEEN 1000 AND 400000;'

# 4개 파일의 성공 로그를 확인한 후에만 앱을 재개한다.
docker compose --env-file .env.production -f compose.prod.yaml up -d --wait --no-deps app
curl --fail https://csletter.hyungyu.dev/actuator/health
```

| 단계 | 목적·영향 | 성공 확인 | 실패 시 복구 |
|---|---|---|---|
| stop app | CSLetter 웹/예약 잠시 중지, DB·타 서비스 유지 | app 중지 | 앱 상태 확인 후 진행 |
| Import loop | 파일별 한 트랜잭션으로 PENDING Topic·Source 추가, 외부 호출 없음 | 4회 종료 0 및 각각 `added=100`; 일치하는 재실행은 `added=0` | 실패한 파일만 롤백, 앞서 성공한 파일은 유지. 원인 해결 뒤 같은 4개 파일 재실행 가능 |
| 건수 조회 | 읽기 전용 요약 | 기존 데이터가 없는 DB 기준 400/20/1000/400000 | 오류·충돌 확인. 삭제·재번호로 우회하지 않음 |
| up/curl | 기존 설정으로 앱 재개 | app healthy, HTTPS `UP` | app만 stop, 기존 SHA 이미지로 복귀. Import된 Topic은 자동 삭제되지 않음 |

Importer는 기존 내용·순서를 수정하지 않는다. 새 Topic만 PENDING으로 추가하고 Letter/Revision/Delivery를 만들지 않으며 수집·LLM·발송을 호출하지 않는다. 4개 파일 전체가 하나의 트랜잭션은 아니다. SourcePolicy 호환은 현재 URL의 실제 접근성·내용 적합성·OpenAI 생성 성공을 보장하지 않는다. 앞부분 미작성 Topic 공백이 남으면 발송은 뒤 글을 건너뛰지 않는다.

## 5. 소규모 실제 검증과 자동화

이 단계는 외부 API 호출·메일 발송 비용이 발생하므로 **사용자가 별도 결정 후 직접 실행**한다. 현재 구현 검증은 모두 Fake/Mock이다.

1. HTTPS 홈 → 개인정보/국외 이전/14세 확인 → 본인 이메일 Magic Link → 같은 브라우저 POST 확인 → 구독 동의/요일 설정. Reply-To 수신도 확인한다.
2. 서명 Webhook과 실제 전달·반송/차단 결과를 확인한다. Provider 접수와 받은편지함 전달을 구분한다. 운영에 `/dev/*`를 열어 테스트하지 않는다.
3. 최소 Topic·공식 Source를 준비하고 모델을 지정한다. `LETTER_GENERATION_PROVIDER=openai`, `OPENAI_CALLS_ENABLED=true`, 초기 `OPENAI_DAILY_CALL_LIMIT=4` 등으로 제한한다. Writer와 Reviewer는 **각각 1회**, 실패도 1회로 센다. 금액 한도가 아니므로 Provider의 프로젝트 지출 제한도 사용자가 설정한다.
4. 검증 준비 후 생성/발송/복구 Scheduler를 선택적으로 true로 바꾸고 app을 재생성한다. KST 평일 02:00/08:00, 복구 30초, 놓친 신규 슬롯 소급 없음. recovery만 켜도 기존 생성 재시도가 LLM을 사용할 수 있지만 동일 quota·중지 설정을 통과한다.
5. 호출 긴급 중지: `OPENAI_CALLS_ENABLED=false`로 수정 후 `up -d --wait --no-deps app`. 반영 전 이미 진행 중인 호출은 취소를 보장하지 않는다. 앱을 즉시 멈추려면 `stop app`(인증·구독도 잠시 중단). 별도의 관리자/분산 제어 시스템은 없다.

일반 사용자와 운영자 모두 `/actuator/metrics*` HTTP 접근은 거부한다. 집계 메트릭은 앱 내부에 유지하고, 당장은 CSLetter 한정 로그와 읽기 전용 DB 건수로 확인한다. DB·쿼리 결과에 이메일/원문 payload를 출력하지 않는다.

## 6. 업데이트·롤백

예약 시각을 피하고 백업 후 기존 app을 stop → 새 SHA 이미지 pull → up한다. 구/신 앱을 동시에 실행하지 않는다. 실패하면 이전 SHA로 돌아가되 **Migration은 되돌아가지 않는다**. V6는 컬럼/테이블 추가라 기존 구조를 보존하지만 향후 스키마 호환성은 매 배포 확인한다. 무조건 DB 복원을 먼저 하지 않는다. PG/볼륨·기존 Traefik은 유지한다.

## 7. DB 백업·복원

사용자만 프로젝트 폴더에서 실행한다. 아래 명령의 대상은 CSLetter PG이며 기존 다른 서비스에는 영향이 없다. 백업은 pg_dump의 일관된 snapshot으로 앱을 멈추지 않아도 된다. 개인정보가 포함되므로 권한을 제한하고 별도 안전한 위치에도 복사하며 **7일 이내 순환 삭제**한다. 설정/EMAIL_LINK_SECRET 백업은 DB dump와 별도 안전하게 관리한다.

```bash
umask 077
mkdir -p backups
backup_path="backups/csletter-$(date -u +%Y%m%dT%H%M%SZ).dump"
if docker compose --env-file .env.production -f compose.prod.yaml exec -T postgres \
  pg_dump -U csletter -d csletter -Fc > "$backup_path.part"; then
  mv "$backup_path.part" "$backup_path"
else
  rm -f "$backup_path.part"
  echo '백업 실패: 기존 정상 백업은 유지됨'
fi
# 성공 조건: 종료 0, 정상 dump의 목록 확인. 데이터 본문을 출력하지 않는다.
docker compose --env-file .env.production -f compose.prod.yaml exec -T postgres \
  pg_restore --list < "$backup_path" > /dev/null
```

하루 1회 실행하고 7일을 넘긴 해당 프로젝트 백업만 제거한다. 자동 cron 설치는 사용자가 결정한다. 복사본도 같은 보존 기간을 지킨다. 백업 실패 시 이전 정상 파일을 보존하고 공간/권한/PG 상태를 확인한다. `down -v`, Flyway clean은 사용하지 않는다.

먼저 **존재하지 않는 새 임시 DB**로 복원을 검증한다. 같은 이름이 이미 있으면 중단하고 다른 이름을 사용한다.

```bash
docker compose --env-file .env.production -f compose.prod.yaml exec -T postgres \
  createdb -U csletter csletter_restore_check
docker compose --env-file .env.production -f compose.prod.yaml exec -T postgres \
  pg_restore -U csletter -d csletter_restore_check --no-owner --no-privileges --exit-on-error < "$backup_path"
docker compose --env-file .env.production -f compose.prod.yaml exec -T postgres \
  psql -U csletter -d csletter_restore_check -c 'SELECT count(*) FROM flyway_schema_history WHERE success;'
# 이 절차에서 만든 임시 DB임을 확인한 경우에만 제거
docker compose --env-file .env.production -f compose.prod.yaml exec -T postgres \
  dropdb -U csletter csletter_restore_check
```

실제 운영 DB 복원은 기존 데이터를 교체하므로 최후 수단이다. 먼저 현재 DB도 백업하고 모든 Scheduler/OPENAI_CALLS_ENABLED=false, app stop을 확인한다. 사용자가 대상 DB·정상 백업을 확인한 후 `pg_restore --clean --if-exists --single-transaction --no-owner --no-privileges -U csletter -d csletter`에 dump를 입력한다. 실패하면 트랜잭션이 롤백되며 정상 백업으로 원인을 해결한다. app을 자동 시작하지 않는다.

**복원 후 자동화는 계속 꺼둔다.** 백업 이후 Provider에 이미 접수된 메일, 유실된 멱등 키·슬롯, 탈퇴·수신 차단을 확인한다. 과거 백업이 탈퇴 사용자를 되살릴 수 있으므로 탈퇴 이후 기록을 확인·재삭제하지 못하면 그 백업으로 공개 서비스를 재개하지 않는다. 소규모 운영자가 복구 시 별도로 확인하는 절차이며, 모든 장해에서 무손실·exactly-once·자동 개인정보 재삭제를 보장하는 시스템은 아니다.

## 참고

- [Spring Boot 3.5 RemoteIpValve 설정](https://docs.spring.io/spring-boot/3.5/appendix/application-properties/index.html)
- [GitHub Actions artifact 전달](https://docs.github.com/en/actions/tutorials/store-and-share-data)
- [Docker 멀티스테이지 target](https://docs.docker.com/build/building/multi-stage/)
- [Docker GitHub Actions 캐시](https://docs.docker.com/build/cache/backends/gha/)
- [GHCR 게시 공식 예시](https://docs.github.com/en/actions/tutorials/publish-packages/publish-docker-images)
- [OpenAI API 데이터 보관](https://developers.openai.com/api/docs/guides/your-data): store=false는 전체 Zero Data Retention을 뜻하지 않는다.
- [Resend 국외 저장·보관](https://resend.com/security/gdpr)
