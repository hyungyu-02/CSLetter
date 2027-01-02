package dev.csletter.admin;

import dev.csletter.email.SafeMarkdown;
import java.util.*;

final class AdminTopicQueries {
    private final AdminRows db;

    private final SafeMarkdown markdown;

    AdminTopicQueries(AdminRows db, SafeMarkdown markdown) {
        this.db = db;

        this.markdown = markdown;
    }

    Map<String, Object> topics(String query, String status, String category, int page) {
        var args = new ArrayList<Object>();
        String where = " WHERE true";
        if (!query.isBlank()) {
            where += " AND position(lower(?) IN lower(t.question))>0";
            args.add(query.strip());
        }
        if (!status.isBlank()) {
            where += " AND t.status=?";
            args.add(status);
        }
        if (!category.isBlank()) {
            where += " AND t.category=?";
            args.add(category);
        }
        String from =
                " FROM topics t LEFT JOIN letters l ON l.topic_id=t.id LEFT JOIN topic_generation_jobs j ON j.topic_id=t.id";
        var result = db.page(
                """
                SELECT t.id,t.sort_order,t.category,t.question,t.status,j.status AS job_status,j.failure_code,j.retry_at,
                    (SELECT max(r.revision) FROM letter_revisions r WHERE r.letter_id=l.id) AS revision,
                    (SELECT count(*) FROM letter_deliveries d WHERE d.letter_id=l.id AND d.status='SENT') AS sent"""
                        + from + where,
                "SELECT count(*)" + from + where,
                "t.sort_order,t.id",
                page,
                args);
        result.put("categories", db.strings("SELECT category FROM topics GROUP BY category ORDER BY min(sort_order)"));
        return result;
    }

    Map<String, Object> topic(UUID id) {
        var found = db.rows(
                """
                SELECT t.id,t.sort_order,t.category,t.question,t.status,t.created_at,l.id AS letter_id,l.status AS letter_status,l.created_at AS published_at,
                    (SELECT count(*) FROM letter_deliveries d WHERE d.letter_id=l.id AND d.status='SENT') AS sent,
                    (SELECT count(*) FROM letter_deliveries d WHERE d.letter_id=l.id AND d.status<>'SENT') AS unsent
                FROM topics t LEFT JOIN letters l ON l.topic_id=t.id WHERE t.id=?""",
                id);
        if (found.isEmpty()) throw new AdminProblem(404, "TOPIC_NOT_FOUND");
        var result = new LinkedHashMap<String, Object>(found.getFirst());
        result.put("sources", db.strings("SELECT url FROM topic_sources WHERE topic_id=? ORDER BY url", id));
        var revisions = db.rows(
                "SELECT revision,title,content_markdown,created_at FROM letter_revisions WHERE letter_id=? ORDER BY revision DESC",
                result.get("letterId"));
        revisions.forEach(revision -> revision.put("html", markdown.toHtml((String) revision.get("contentMarkdown"))));
        result.put("revisions", revisions);
        var job = db.rows(
                "SELECT status,cycle,attempt_count,started_at,completed_at,retry_at,failure_stage,failure_code FROM topic_generation_jobs WHERE topic_id=?",
                id);
        result.put("job", job.isEmpty() ? null : job.getFirst());
        result.put(
                "attempts",
                db.rows(
                        "SELECT id,cycle,attempt,status,started_at,completed_at,failure_stage,failure_code,draft,review,rule_issues,research FROM generation_attempts WHERE topic_id=? ORDER BY cycle DESC,attempt DESC",
                        id));
        result.put(
                "calls",
                db.rows(
                        """
                SELECT c.attempt_id,c.role,c.status,c.requested_model,c.actual_model,c.prompt_version,c.input_tokens,c.cached_input_tokens,c.output_tokens,c.failure_code,c.created_at
                FROM generation_calls c JOIN generation_attempts a ON a.id=c.attempt_id WHERE a.topic_id=? ORDER BY c.created_at""",
                        id));
        return result;
    }
}
