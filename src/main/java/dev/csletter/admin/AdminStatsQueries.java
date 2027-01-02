package dev.csletter.admin;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;

final class AdminStatsQueries {
    private final AdminRows db;
    private final Clock clock;
    private final ZoneId zone;

    AdminStatsQueries(AdminRows db, Clock clock, ZoneId zone) {
        this.db = db;
        this.clock = clock;
        this.zone = zone;
    }

    /** 날짜는 모두 KST입니다. 탈퇴한 회원의 행은 삭제되므로 과거 가입·발송 수도 그만큼 줄어듭니다. */
    Map<String, Object> stats(int days) {
        int span = Math.clamp(days, 7, 365);
        LocalDate from = today().minusDays(span - 1L);
        var since = Timestamp.from(from.atStartOfDay(zone).toInstant());
        var result = new LinkedHashMap<String, Object>();
        result.put("days", span);

        result.put("daily", daily(from, since));
        addDeliveryStats(result, since);
        addGenerationStats(result, since);
        addSubscriptionStats(result);
        addCategoryStats(result);
        return result;
    }

    private List<Map<String, Object>> daily(LocalDate from, Timestamp since) {
        return db.rows(
                """
                WITH days AS (SELECT generate_series(CAST(? AS date), CAST(? AS date), INTERVAL '1 day')::date AS day),
                joined AS (SELECT (created_at AT TIME ZONE 'Asia/Seoul')::date AS day, count(*) AS n FROM users WHERE created_at>=? GROUP BY 1),
                sent AS (SELECT (sent_at AT TIME ZONE 'Asia/Seoul')::date AS day, count(*) AS n FROM letter_deliveries WHERE sent_at>=? GROUP BY 1),
                tries AS (SELECT (started_at AT TIME ZONE 'Asia/Seoul')::date AS day, count(*) FILTER (WHERE status='PASSED') AS passed,
                    count(*) FILTER (WHERE status IN ('FAILED','ABANDONED')) AS failed FROM generation_attempts WHERE started_at>=? GROUP BY 1),
                calls AS (SELECT (created_at AT TIME ZONE 'Asia/Seoul')::date AS day, count(*) AS n, COALESCE(sum(input_tokens),0) AS input,
                    COALESCE(sum(output_tokens),0) AS output FROM generation_calls WHERE created_at>=? GROUP BY 1)
                SELECT d.day, COALESCE(j.n,0) AS signups, COALESCE(s.n,0) AS sent, COALESCE(t.passed,0) AS passed, COALESCE(t.failed,0) AS failed,
                    COALESCE(c.n,0) AS calls, COALESCE(c.input,0) AS input_tokens, COALESCE(c.output,0) AS output_tokens
                FROM days d LEFT JOIN joined j USING(day) LEFT JOIN sent s USING(day) LEFT JOIN tries t USING(day) LEFT JOIN calls c USING(day)
                ORDER BY d.day""",
                java.sql.Date.valueOf(from),
                java.sql.Date.valueOf(today()),
                since,
                since,
                since,
                since);
    }

    private void addDeliveryStats(Map<String, Object> result, Timestamp since) {
        result.put(
                "outcomes",
                db.rows(
                        """
                SELECT x.outcome AS name, count(*) AS count FROM letter_deliveries d JOIN delivery_dispatches x ON x.delivery_id=d.id
                WHERE d.sent_at>=? GROUP BY 1 ORDER BY 2 DESC""",
                        since));
        result.put(
                "deliveryFailures",
                db.rows(
                        """
                SELECT d.failure_code AS name, count(*) AS count FROM letter_deliveries d WHERE d.status='FAILED' GROUP BY 1 ORDER BY 2 DESC"""));
    }

    private void addGenerationStats(Map<String, Object> result, Timestamp since) {
        result.put(
                "generationFailures",
                db.rows(
                        """
                SELECT COALESCE(failure_stage,'-') || ' / ' || COALESCE(failure_code,'-') AS name, count(*) AS count FROM generation_attempts
                WHERE status IN ('FAILED','ABANDONED') AND started_at>=? GROUP BY 1 ORDER BY 2 DESC""",
                        since));
        result.put(
                "models",
                db.rows(
                        """
                SELECT role, COALESCE(actual_model,requested_model) AS model, count(*) AS calls, COALESCE(sum(input_tokens),0) AS input_tokens,
                    COALESCE(sum(cached_input_tokens),0) AS cached_tokens, COALESCE(sum(output_tokens),0) AS output_tokens
                FROM generation_calls WHERE created_at>=? GROUP BY 1,2 ORDER BY 1,2""",
                        since));
    }

    private void addSubscriptionStats(Map<String, Object> result) {
        result.put(
                "weekdays",
                db.rows(
                        """
                SELECT w.day AS name, count(s.id) AS count
                FROM unnest(ARRAY['MONDAY','TUESDAY','WEDNESDAY','THURSDAY','FRIDAY']) WITH ORDINALITY AS w(day,position)
                LEFT JOIN subscription_schedules d ON d.weekday=w.day LEFT JOIN subscriptions s ON s.id=d.subscription_id AND s.status='ACTIVE'
                GROUP BY w.day,w.position ORDER BY w.position"""));
        result.put(
                "progress",
                db.rows(
                        """
                SELECT b.name, count(p.user_id) AS count
                FROM (VALUES (1,'0통',0,0),(2,'1–5통',1,5),(3,'6–20통',6,20),(4,'21–60통',21,60),(5,'61통 이상',61,1000000)) AS b(position,name,low,high)
                LEFT JOIN (SELECT s.user_id,(SELECT count(*) FROM letter_deliveries d WHERE d.user_id=s.user_id AND d.status='SENT') AS received
                    FROM subscriptions s WHERE s.status='ACTIVE') p ON p.received BETWEEN b.low AND b.high
                GROUP BY b.position,b.name ORDER BY b.position"""));
    }

    private void addCategoryStats(Map<String, Object> result) {
        result.put(
                "categories",
                db.rows(
                        """
                SELECT t.category AS name, count(*) AS topics, count(l.id) AS letters,
                    COALESCE(sum((SELECT count(*) FROM letter_deliveries d WHERE d.letter_id=l.id AND d.status='SENT')),0) AS sent
                FROM topics t LEFT JOIN letters l ON l.topic_id=t.id AND l.status='ACTIVE' WHERE t.status<>'ARCHIVED'
                GROUP BY 1 ORDER BY min(t.sort_order)"""));
    }

    private LocalDate today() {
        return clock.instant().atZone(zone).toLocalDate();
    }
}
