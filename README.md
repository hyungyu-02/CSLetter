# CSLetter

선택한 평일 아침, CS 면접 질문과 해설을 이메일로 받아보는 학습 서비스입니다.

## 주요 기능

- 이메일 링크를 통한 가입·로그인
- 학습 요일 선택과 구독 일시정지·재개
- 공식 자료를 바탕으로 한 AI 콘텐츠 생성·검증
- 개인별 학습 진도에 따른 순차 발송

## 기술 스택

- **Backend:** Java 21, Spring Boot, Spring Security, Spring Data JPA
- **Database:** PostgreSQL 17, Flyway
- **AI / Email:** OpenAI, Resend, Mailpit
- **Build / Test:** Gradle, JUnit 5, Testcontainers, Docker Compose

## 로컬 실행

JDK 21과 Docker Compose가 필요합니다.

```bash
test -f .env || cp .env.example .env
docker compose up -d --wait postgres mailpit

set -a
source .env
set +a
./gradlew bootRun
```

- 애플리케이션: [http://localhost:8080](http://localhost:8080)
- 메일 확인: [http://localhost:18025](http://localhost:18025)

로컬에서는 Fake LLM과 Mailpit을 사용하므로 외부 API 키 없이 실행할 수 있습니다.

## 테스트

Docker가 실행 중인 상태에서:

```bash
./gradlew clean build
```

통합 테스트는 별도의 임시 PostgreSQL·Mailpit을 사용합니다. 유료 OpenAI 테스트는 기본 실행에서 제외됩니다.
