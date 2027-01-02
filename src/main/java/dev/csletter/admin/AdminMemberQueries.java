package dev.csletter.admin;

import java.util.*;

final class AdminMemberQueries {
    /** 계정 차단과 90일 수신자 지문을 합친 실제 차단 상태. 스팸 신고를 우선합니다. */
    static final String BLOCK =
            """
            (SELECT b.reason FROM (SELECT e.reason FROM email_suppressions e WHERE e.user_id=u.id
                UNION ALL SELECT r.reason FROM recipient_suppressions r WHERE r.expires_at>now()
                    AND r.recipient_hash=encode(sha256(convert_to('csletter-recipient/v1:' || u.email,'UTF8')),'hex')) b
             ORDER BY b.reason='COMPLAINED' DESC LIMIT 1)""";

    private static final String WEEKDAYS =
            "(SELECT string_agg(w.weekday,',') FROM subscription_schedules w WHERE w.subscription_id=s.id)";
    static final String HELD = "d.status<>'SENT' AND x.failure_kind IN ('EXHAUSTED','REVIEW','PERMANENT')";
    private static final String DELIVERY =
            """
            SELECT d.id,d.user_id,u.email,l.topic_id,r.title,r.revision,d.scheduled_at,d.sent_at,d.status,d.attempt_count,d.failure_code,
                   x.failure_kind,x.retry_at,x.provider,COALESCE(x.outcome,'NONE') AS outcome,x.outcome_at,x.provider_message_id
            FROM letter_deliveries d JOIN users u ON u.id=d.user_id JOIN letters l ON l.id=d.letter_id
            JOIN letter_revisions r ON r.id=d.revision_id LEFT JOIN delivery_dispatches x ON x.delivery_id=d.id\s""";

    private final AdminRows db;
    private final AdminAccess access;

    AdminMemberQueries(AdminRows db, AdminAccess access) {
        this.db = db;
        this.access = access;
    }

    Map<String, Object> members(String email, String state, int page) {
        var args = new ArrayList<Object>();
        String where = " WHERE true";
        if (email != null && !email.isBlank()) {
            where += " AND position(? IN u.email)>0";
            args.add(email.strip().toLowerCase(Locale.ROOT));
        }
        where += switch (state == null ? "" : state) {
            case "" -> "";
            case "ACTIVE", "PAUSED" -> " AND s.status='" + state + "'";
            case "NONE" -> " AND s.id IS NULL";
            case "BLOCKED" -> " AND " + BLOCK + " IS NOT NULL";
            default -> throw new IllegalArgumentException("Unknown member state");
        };
        String from = " FROM users u LEFT JOIN subscriptions s ON s.user_id=u.id";
        return db.page(
                "SELECT u.id,u.email,u.created_at,s.status," + WEEKDAYS + " AS weekdays," + BLOCK
                        + """
                 AS block_reason,(SELECT count(*) FROM letter_deliveries d WHERE d.user_id=u.id AND d.status='SENT') AS received,
                (SELECT max(d.sent_at) FROM letter_deliveries d WHERE d.user_id=u.id) AS last_sent_at"""
                        + from + where,
                "SELECT count(*)" + from + where,
                "u.created_at DESC,u.id",
                page,
                args);
    }

    Map<String, Object> member(UUID id) {
        var found = db.rows(
                """
                SELECT u.id,u.email,u.created_at,u.email_verified_at,u.privacy_version,u.privacy_consented_at,s.status,s.created_at AS subscribed_at,
                    s.schedule_changed_at,s.last_delivery_slot,s.consent_version,s.consented_at,"""
                        + WEEKDAYS + " AS weekdays," + BLOCK
                        + """
                 AS block_reason FROM users u LEFT JOIN subscriptions s ON s.user_id=u.id WHERE u.id=?""",
                id);
        if (found.isEmpty()) throw new AdminProblem(404, "USER_NOT_FOUND");
        var result = new LinkedHashMap<String, Object>(found.getFirst());
        result.put("admin", access.isAdminEmail((String) result.get("email")));
        result.put("deliveries", db.rows(DELIVERY + "WHERE d.user_id=? ORDER BY d.scheduled_at DESC", id));
        return result;
    }

    Map<String, Object> deliveries(String state, int page) {
        String where =
                switch (state) {
                    case "" -> "WHERE true";
                    case "SENT" -> "WHERE d.status='SENT'";
                    case "HELD" -> "WHERE " + HELD;
                    case "WAITING" ->
                        "WHERE d.status<>'SENT' AND (x.failure_kind IS NULL OR x.failure_kind IN ('RETRYABLE','UNKNOWN'))";
                    case "UNDELIVERED" -> "WHERE x.outcome IN ('FAILED','BOUNCED','COMPLAINED','SUPPRESSED')";
                    default -> throw new IllegalArgumentException("Unknown delivery state");
                };
        return db.page(
                DELIVERY + where,
                "SELECT count(*) FROM letter_deliveries d LEFT JOIN delivery_dispatches x ON x.delivery_id=d.id "
                        + where,
                "d.scheduled_at DESC,d.id",
                page,
                List.of());
    }
}
