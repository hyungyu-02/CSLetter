package dev.csletter.archive;

import static org.hamcrest.Matchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import dev.csletter.auth.UserPrincipal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class LetterArchiveIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PG::getJdbcUrl);
        registry.add("spring.datasource.username", PG::getUsername);
        registry.add("spring.datasource.password", PG::getPassword);
    }

    static final Instant DAY1 = Instant.parse("2026-11-02T23:00:00Z");

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MockMvc mvc;

    UserPrincipal reader, other;
    int order;

    @BeforeEach
    void reset() {
        jdbc.execute(
                "TRUNCATE delivery_dispatches, letter_deliveries, letter_revisions, letters, topics, subscription_schedules, subscriptions, users CASCADE");
        reader = account("reader@example.com");
        other = account("other@example.com");
        order = 0;
    }

    @Test
    void listsOnlyOwnSentActiveLettersNewestFirstWithLatestRevision() throws Exception {
        UUID first = letter("자료구조", "ACTIVE", "배열 v1", "본문");
        delivered(reader, first, "SENT", DAY1);
        revise(first, 2, "배열 v2");
        UUID second = letter("네트워크", "ACTIVE", "TCP", "본문");
        delivered(reader, second, "SENT", DAY1.plusSeconds(86_400));
        UUID retired = letter("운영체제", "ARCHIVED", "내려간 레터", "본문");
        delivered(reader, retired, "SENT", DAY1.plusSeconds(2 * 86_400));
        UUID pending = letter("데이터베이스", "ACTIVE", "아직 발송 전", "본문");
        delivered(reader, pending, "PENDING", null);
        UUID othersOnly = letter("보안", "ACTIVE", "다른 사람 레터", "본문");
        delivered(other, othersOnly, "SENT", DAY1);

        mvc.perform(get("/api/me/letters").with(user(reader)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].letterId").value(second.toString()))
                .andExpect(jsonPath("$[0].number").value(2))
                .andExpect(jsonPath("$[0].category").value("네트워크"))
                .andExpect(jsonPath("$[1].title").value("배열 v2"))
                .andExpect(jsonPath("$[1].number").value(1));
    }

    @Test
    void detailIsHiddenUnlessReceivedAndActive() throws Exception {
        UUID mine = letter("자료구조", "ACTIVE", "배열", "본문");
        delivered(reader, mine, "SENT", DAY1);
        UUID othersOnly = letter("보안", "ACTIVE", "다른 사람 레터", "본문");
        delivered(other, othersOnly, "SENT", DAY1);
        UUID pending = letter("데이터베이스", "ACTIVE", "발송 전", "본문");
        delivered(reader, pending, "PENDING", null);
        UUID retired = letter("운영체제", "ARCHIVED", "내려간 레터", "본문");
        delivered(reader, retired, "SENT", DAY1.plusSeconds(86_400));

        mvc.perform(get("/api/me/letters/" + mine).with(user(reader))).andExpect(status().isOk());
        for (UUID hidden : new UUID[] {othersOnly, pending, retired, UUID.randomUUID()})
            mvc.perform(get("/api/me/letters/" + hidden).with(user(reader))).andExpect(status().isNotFound());
        mvc.perform(get("/api/me/letters/not-a-uuid").with(user(reader))).andExpect(status().isBadRequest());
    }

    @Test
    void detailShowsTheLatestRevisionInsteadOfTheDeliveredOne() throws Exception {
        UUID letter = letter("자료구조", "ACTIVE", "배열", "받은 본문");
        delivered(reader, letter, "SENT", DAY1);
        revise(letter, 2, "배열", "두 번째 본문");
        revise(letter, 3, "배열 개정", "세 번째 본문");
        mvc.perform(get("/api/me/letters/" + letter).with(user(reader)))
                .andExpect(jsonPath("$.title").value("배열 개정"))
                .andExpect(jsonPath("$.html", containsString("세 번째 본문")))
                .andExpect(jsonPath("$.sentAt").value(DAY1.toString()));
    }

    @Test
    void detailIsSanitizedAndLinksNeighbours() throws Exception {
        UUID first = letter("자료구조", "ACTIVE", "첫째", "본문");
        delivered(reader, first, "SENT", DAY1);
        UUID middle = letter(
                "자료구조",
                "ACTIVE",
                "둘째",
                """
                ## 해시

                <script>alert(1)</script>

                [위험](javascript:alert(1)) [공식 문서](https://docs.oracle.com)

                <img src=x onerror=alert(1)>
                """);
        delivered(reader, middle, "SENT", DAY1.plusSeconds(86_400));
        UUID last = letter("자료구조", "ACTIVE", "셋째", "본문");
        delivered(reader, last, "SENT", DAY1.plusSeconds(2 * 86_400));

        mvc.perform(get("/api/me/letters/" + middle).with(user(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.number").value(2))
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.previousLetterId").value(first.toString()))
                .andExpect(jsonPath("$.nextLetterId").value(last.toString()))
                .andExpect(jsonPath("$.html", containsString("<h2>해시</h2>")))
                .andExpect(jsonPath("$.html", containsString("<a href=\"https://docs.oracle.com\">공식 문서</a>")))
                .andExpect(jsonPath("$.html", not(containsString("<script"))))
                .andExpect(jsonPath("$.html", not(containsString("<img"))))
                .andExpect(jsonPath("$.html", not(containsString("javascript:"))));
        mvc.perform(get("/api/me/letters/" + first).with(user(reader)))
                .andExpect(jsonPath("$.previousLetterId").value(nullValue()));
    }

    @Test
    void requiresLoginButPagesArePublic() throws Exception {
        mvc.perform(get("/api/me/letters")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me/letters/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
        for (String page : new String[] {
            "/archive/index.html",
            "/archive/letter.html",
            "/archive/archive.js",
            "/archive/letter.js",
            "/archive/archive.css"
        }) mvc.perform(get(page)).andExpect(status().isOk());
        mvc.perform(get("/api/me/letters").with(user(reader))).andExpect(jsonPath("$", hasSize(0)));
    }

    private UserPrincipal account(String email) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO users(id,email,created_at,email_verified_at) VALUES(?,?,?,?)",
                id,
                email,
                Timestamp.from(DAY1),
                Timestamp.from(DAY1));
        return new UserPrincipal(id, email);
    }

    private UUID letter(String category, String status, String title, String markdown) {
        UUID topic = UUID.randomUUID(), letter = UUID.randomUUID();
        long sort = 1000L + order++;
        jdbc.update(
                "INSERT INTO topics(id,category,question,sort_order,status,created_at) VALUES(?,?,?,?,'GENERATED',?)",
                topic,
                category,
                title + "?",
                sort,
                Timestamp.from(DAY1));
        jdbc.update(
                "INSERT INTO letters(id,topic_id,sort_order,status,created_at) VALUES(?,?,?,?,?)",
                letter,
                topic,
                sort,
                status,
                Timestamp.from(DAY1));
        revise(letter, 1, title, markdown);
        return letter;
    }

    private void revise(UUID letter, int revision, String title) {
        revise(letter, revision, title, "새 본문");
    }

    private void revise(UUID letter, int revision, String title, String markdown) {
        jdbc.update(
                "INSERT INTO letter_revisions(id,letter_id,revision,title,content_markdown,created_at) VALUES(?,?,?,?,?,?)",
                UUID.randomUUID(),
                letter,
                revision,
                title,
                markdown,
                Timestamp.from(DAY1));
    }

    private void delivered(UserPrincipal user, UUID letter, String status, Instant sentAt) {
        UUID revision = jdbc.queryForObject(
                "SELECT id FROM letter_revisions WHERE letter_id=? AND revision=1", UUID.class, letter);
        jdbc.update(
                "INSERT INTO letter_deliveries(id,user_id,letter_id,revision_id,scheduled_at,status,attempt_count,sent_at,created_at) VALUES(?,?,?,?,?,?,1,?,?)",
                UUID.randomUUID(),
                user.userId(),
                letter,
                revision,
                Timestamp.from(sentAt != null ? sentAt : DAY1.plusSeconds(86_400L * (100 + order++))),
                status,
                sentAt == null ? null : Timestamp.from(sentAt),
                Timestamp.from(DAY1));
    }
}
