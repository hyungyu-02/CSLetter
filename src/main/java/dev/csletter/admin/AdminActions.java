package dev.csletter.admin;

import dev.csletter.curriculum.*;
import dev.csletter.delivery.*;
import dev.csletter.email.*;
import dev.csletter.generation.*;
import dev.csletter.scheduler.AutomationService;
import dev.csletter.settings.RuntimeSettings;
import dev.csletter.subscription.SubscriptionService;
import dev.csletter.user.*;
import jakarta.annotation.PreDestroy;
import java.time.DayOfWeek;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import org.slf4j.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 관리자 조작. 상태 전이는 기존 도메인 서비스를 그대로 부르고, 여기서는 관리자만의 안전 검사와 기록을 더합니다.
 * DB만 바꾸는 조작은 기록과 한 트랜잭션입니다. 외부 호출이 있는 조작은 호출 전에 기록해 실패해도 흔적이 남습니다.
 */
@Service
public class AdminActions {
    private static final Logger log = LoggerFactory.getLogger(AdminActions.class);
    private final JdbcTemplate jdbc;
    private final AdminAudit audit;
    private final AdminAccess access;
    private final UserRepository users;
    private final SubscriptionService subscriptions;
    private final AccountDeletionService accounts;
    private final CurriculumService curriculum;
    private final CurriculumImporter importer;
    private final SafeMarkdown markdown;
    private final GenerationStore generationStore;
    private final LetterGenerationService generation;
    private final LlmProvider llm;
    private final LetterDispatchService dispatch;
    private final AutomationService automation;
    private final RuntimeSettings settings;
    // 생성은 몇 분, 발송은 회원 수만큼 걸리므로 요청 스레드와 분리합니다. 중복 실행은 DB 리스가 막습니다.
    private final ExecutorService background = Executors.newFixedThreadPool(2);

    public AdminActions(
            JdbcTemplate jdbc,
            AdminAudit audit,
            AdminAccess access,
            UserRepository users,
            SubscriptionService subscriptions,
            AccountDeletionService accounts,
            CurriculumService curriculum,
            CurriculumImporter importer,
            SafeMarkdown markdown,
            GenerationStore generationStore,
            LetterGenerationService generation,
            LlmProvider llm,
            LetterDispatchService dispatch,
            AutomationService automation,
            RuntimeSettings settings) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.access = access;
        this.users = users;
        this.subscriptions = subscriptions;
        this.accounts = accounts;
        this.curriculum = curriculum;
        this.importer = importer;
        this.markdown = markdown;
        this.generationStore = generationStore;
        this.generation = generation;
        this.llm = llm;
        this.dispatch = dispatch;
        this.automation = automation;
        this.settings = settings;
    }

    @PreDestroy
    void stop() {
        background.shutdownNow();
    }

    // ---- 회원 ----
    @Transactional
    public void pauseMember(UUID admin, UUID user) {
        subscriptions.pauseSubscription(user);
        audit.record(admin, "MEMBER_PAUSE", user, null);
    }

    @Transactional
    public void resumeMember(UUID admin, UUID user) {
        if (blockReason(user).isPresent()) throw new AdminProblem(409, "MEMBER_BLOCKED");
        subscriptions.resumeSubscription(user);
        audit.record(admin, "MEMBER_RESUME", user, null);
    }

    @Transactional
    public void changeWeekdays(UUID admin, UUID user, List<DayOfWeek> weekdays) {
        subscriptions.updateSchedule(user, weekdays);
        audit.record(
                admin,
                "MEMBER_SCHEDULE",
                user,
                weekdays.stream().sorted().map(Enum::name).collect(Collectors.joining(",")));
    }

    /** 반송·Provider 차단만 풉니다. 스팸 신고는 수신 거부 의사이므로 관리자도 풀 수 없습니다. 구독은 계속 정지 상태입니다. */
    @Transactional
    public void unblockMember(UUID admin, UUID user) {
        String email = users.lockById(user)
                .orElseThrow(() -> new AdminProblem(404, "USER_NOT_FOUND"))
                .getEmail();
        String reason = blockReason(user).orElseThrow(() -> new AdminProblem(409, "MEMBER_NOT_BLOCKED"));
        if (reason.equals("COMPLAINED")) throw new AdminProblem(409, "COMPLAINT_IS_FINAL");
        jdbc.update("DELETE FROM email_suppressions WHERE user_id=?", user);
        jdbc.update("DELETE FROM recipient_suppressions WHERE recipient_hash=?", RecipientPolicy.hash(email));
        audit.record(admin, "MEMBER_UNBLOCK", user, reason);
    }

    @Transactional
    public void deleteMember(UUID admin, UUID user, String confirmEmail) {
        String email = users.findById(user)
                .orElseThrow(() -> new AdminProblem(404, "USER_NOT_FOUND"))
                .getEmail();
        if (access.isAdminEmail(email)) throw new AdminProblem(409, "ADMIN_ACCOUNT");
        if (confirmEmail == null || !email.equals(confirmEmail.strip().toLowerCase(Locale.ROOT)))
            throw new AdminProblem(400, "CONFIRMATION_MISMATCH");
        accounts.delete(user);
        audit.record(admin, "MEMBER_DELETE", null, null); // 누구를 지웠는지는 남기지 않습니다.
    }

    /** 계정 차단과 90일 지문 중 하나라도 있으면 발송이 막힙니다. 스팸 신고를 우선합니다. */
    private Optional<String> blockReason(UUID user) {
        return jdbc
                .queryForList(
                        """
                SELECT reason FROM (SELECT reason FROM email_suppressions WHERE user_id=?
                    UNION ALL SELECT r.reason FROM recipient_suppressions r JOIN users u
                        ON r.recipient_hash=encode(sha256(convert_to('csletter-recipient/v1:' || u.email,'UTF8')),'hex')
                        WHERE u.id=? AND r.expires_at>now()) x
                ORDER BY reason='COMPLAINED' DESC LIMIT 1""",
                        String.class,
                        user,
                        user)
                .stream()
                .findFirst();
    }

    // ---- 주제·레터 ----
    @Transactional
    public UUID addTopic(UUID admin, String category, String question, Long sortOrder, List<String> sources) {
        long order = sortOrder != null
                ? sortOrder
                : jdbc.queryForObject("SELECT COALESCE(max(sort_order),0)+1000 FROM topics", Long.class);
        requireAfterPublished(order);
        UUID id = UUID.randomUUID();
        importer.importEntries(List.of(new CurriculumImporter.Entry(id, category, question, order, sources)));
        audit.record(admin, "TOPIC_ADD", id, "순서 " + order);
        return id;
    }

    @Transactional
    public void moveTopic(UUID admin, UUID topic, long sortOrder) {
        long before = topicRow(topic);
        if (jdbc.queryForObject("SELECT count(*) FROM letters WHERE topic_id=?", Integer.class, topic) == 0)
            requireAfterPublished(sortOrder);
        if (jdbc.queryForObject(
                        "SELECT count(*) FROM topics WHERE sort_order=? AND id<>?", Integer.class, sortOrder, topic)
                > 0) throw new AdminProblem(409, "SORT_ORDER_TAKEN");
        curriculum.moveTopic(topic, sortOrder);
        audit.record(admin, "TOPIC_MOVE", topic, before + " → " + sortOrder);
    }

    /** 보내지 못한 발송이 남은 레터를 내리면 그 회원의 진도가 멈추므로 거절합니다. */
    @Transactional
    public void archiveTopic(UUID admin, UUID topic) {
        topicRow(topic);
        jdbc.queryForList("SELECT id FROM topics WHERE id=? FOR UPDATE", topic);
        if (jdbc.queryForObject(
                        "SELECT count(*) FROM letter_deliveries d JOIN letters l ON l.id=d.letter_id WHERE l.topic_id=? AND d.status<>'SENT'",
                        Integer.class,
                        topic)
                > 0) throw new AdminProblem(409, "UNSENT_DELIVERIES_EXIST");
        curriculum.archiveTopic(topic);
        audit.record(admin, "TOPIC_ARCHIVE", topic, null);
    }

    /** 새 Revision을 추가합니다. 이미 만든 발송은 이전 본문을 유지하고, 지난 레터 화면에는 새 본문이 보입니다. */
    @Transactional
    public int reviseLetter(UUID admin, UUID topic, int baseRevision, String title, String content) {
        var letter =
                jdbc
                        .queryForList("SELECT id FROM letters WHERE topic_id=? AND status='ACTIVE'", UUID.class, topic)
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new AdminProblem(409, "LETTER_NOT_ACTIVE"));
        if (content == null || preview(content).isBlank()) throw new AdminProblem(400, "EMPTY_LETTER");
        int revision = curriculum.revise(letter, title, content).getRevision();
        if (revision != baseRevision + 1) throw new AdminProblem(409, "LETTER_CHANGED"); // 롤백합니다.
        audit.record(admin, "LETTER_REVISE", topic, "Revision " + revision);
        return revision;
    }

    public String preview(String content) {
        return markdown.toHtml(content);
    }

    public void generateNow(UUID admin, UUID topic) {
        if (llm.name().equals("disabled")) throw new AdminProblem(503, "PROVIDER_DISABLED");
        generationStore.endWait(topic);
        audit.record(admin, "TOPIC_GENERATE", topic, null);
        background.execute(() -> {
            try {
                generation.generate(topic);
            } catch (Exception failure) {
                log.warn("Admin generation failed code={}", failure.getClass().getSimpleName());
            }
        });
    }

    // ---- 발송·작업·설정 ----
    public DispatchStore.DispatchInfo resend(UUID admin, UUID delivery) {
        if (settings.paused(RuntimeSettings.Key.DELIVERY_PAUSED)) throw new AdminProblem(409, "DELIVERY_PAUSED");
        audit.record(admin, "DELIVERY_RESEND", delivery, null);
        return dispatch.resend(delivery);
    }

    public void startToday(UUID admin, String kind) {
        if (!Set.of("GENERATION", "DELIVERY").contains(kind)) throw new IllegalArgumentException("Unknown job kind");
        if (settings.paused(
                kind.equals("DELIVERY") ? RuntimeSettings.Key.DELIVERY_PAUSED : RuntimeSettings.Key.GENERATION_PAUSED))
            throw new AdminProblem(409, "JOB_PAUSED");
        try {
            automation.startToday(kind, background);
        } catch (IllegalStateException refused) {
            throw new AdminProblem(409, refused.getMessage());
        }
        audit.record(admin, "JOB_START", null, kind);
    }

    @Transactional
    public void changeSetting(UUID admin, RuntimeSettings.Key key, Integer value) {
        String before = settings.override(key).map(String::valueOf).orElse("기본값");
        settings.set(key, value);
        audit.record(admin, "SETTING_CHANGE", null, key + ": " + before + " → " + (value == null ? "기본값" : value));
    }

    private long topicRow(UUID topic) {
        return jdbc.queryForList("SELECT sort_order FROM topics WHERE id=?", Long.class, topic).stream()
                .findFirst()
                .orElseThrow(() -> new AdminProblem(404, "TOPIC_NOT_FOUND"));
    }

    /** 아직 글이 없는 주제가 공개된 레터 앞에 놓이면 뒤 레터의 발송이 모두 멈춥니다. */
    private void requireAfterPublished(long order) {
        if (order
                <= jdbc.queryForObject(
                        "SELECT COALESCE(max(sort_order),0) FROM letters WHERE status='ACTIVE'", Long.class))
            throw new AdminProblem(409, "ORDER_BEFORE_PUBLISHED");
    }
}
