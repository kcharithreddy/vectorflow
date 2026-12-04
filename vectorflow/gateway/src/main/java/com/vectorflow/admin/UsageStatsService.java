package com.vectorflow.admin;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

/**
 * Aggregates for the admin usage dashboard, computed in PostgreSQL.
 * Only counts and question/answer text are returned - never user emails.
 */
@Service
@RequiredArgsConstructor
public class UsageStatsService {

    static final int MAX_DAYS = 90;
    static final int TOP = 5;
    static final int RECENT_FEEDBACK = 10;
    static final int EXCERPT = 300;

    private final JdbcTemplate jdbc;

    public record LabelCount(String label, long count) {}

    public record DayCount(String date, long count) {}

    public record FeedbackItem(String question, String answer, String note, String at) {}

    public record UsageStats(int days, long users, long activeUsers7d, long documents, long conversations,
                             long questions, long answers, long sharedConversations, long helpful, long notHelpful,
                             Double satisfaction, List<DayCount> questionsPerDay, List<LabelCount> answerTypes,
                             List<LabelCount> models, List<LabelCount> topDocuments,
                             List<FeedbackItem> recentNegativeFeedback) {}

    @Transactional(readOnly = true)
    public UsageStats stats(int days) {
        int d = Math.max(1, Math.min(MAX_DAYS, days));
        Map<String, Object> t = jdbc.queryForMap("""
                SELECT (SELECT count(*) FROM users)                                   AS users,
                       (SELECT count(*) FROM documents)                               AS documents,
                       (SELECT count(*) FROM conversations)                           AS conversations,
                       (SELECT count(*) FROM messages WHERE role = 'user')            AS questions,
                       (SELECT count(*) FROM messages WHERE role = 'assistant')       AS answers,
                       (SELECT count(*) FROM conversations WHERE share_token IS NOT NULL) AS shared,
                       (SELECT count(*) FROM messages WHERE feedback = 1)             AS helpful,
                       (SELECT count(*) FROM messages WHERE feedback = -1)            AS not_helpful,
                       (SELECT count(DISTINCT c.user_id) FROM messages m
                          JOIN conversations c ON c.id = m.conversation_id
                         WHERE m.role = 'user' AND m.created_at >= now() - interval '7 days') AS active_users
                """);
        long helpful = num(t, "helpful");
        long notHelpful = num(t, "not_helpful");
        Double satisfaction = helpful + notHelpful == 0 ? null
                : Math.round(1000.0 * helpful / (helpful + notHelpful)) / 1000.0;

        List<DayCount> perDay = jdbc.query("""
                SELECT to_char(day, 'YYYY-MM-DD') AS day, count(m.id) AS n
                  FROM generate_series(current_date - (? - 1), current_date, interval '1 day') AS day
                  LEFT JOIN messages m ON m.role = 'user' AND m.created_at >= day AND m.created_at < day + interval '1 day'
                 GROUP BY day ORDER BY day
                """, (rs, i) -> new DayCount(rs.getString("day"), rs.getLong("n")), d);

        List<LabelCount> answerTypes = labelCounts(
                "SELECT coalesce(answer_type, 'unlabelled') AS label, count(*) AS n FROM messages "
                        + "WHERE role = 'assistant' GROUP BY 1 ORDER BY 2 DESC, 1");
        List<LabelCount> models = labelCounts(
                "SELECT coalesce(model, 'unknown') AS label, count(*) AS n FROM messages "
                        + "WHERE role = 'assistant' GROUP BY 1 ORDER BY 2 DESC, 1");
        List<LabelCount> topDocuments = labelCounts("""
                SELECT s ->> 'title' AS label, count(*) AS n
                  FROM messages m, jsonb_array_elements(m.sources) AS s
                 WHERE m.role = 'assistant' AND jsonb_typeof(m.sources) = 'array'
                 GROUP BY 1 ORDER BY 2 DESC, 1 LIMIT %d
                """.formatted(TOP));

        List<FeedbackItem> negative = jdbc.query("""
                SELECT a.content AS answer, a.feedback_note AS note, a.feedback_at AS at,
                       (SELECT q.content FROM messages q
                         WHERE q.conversation_id = a.conversation_id AND q.role = 'user' AND q.created_at <= a.created_at
                         ORDER BY q.created_at DESC LIMIT 1) AS question
                  FROM messages a
                 WHERE a.feedback = -1
                 ORDER BY a.feedback_at DESC NULLS LAST LIMIT %d
                """.formatted(RECENT_FEEDBACK), (rs, i) -> {
            Timestamp at = rs.getTimestamp("at");
            return new FeedbackItem(excerpt(rs.getString("question")), excerpt(rs.getString("answer")),
                    rs.getString("note"), at == null ? null : at.toLocalDateTime().toString());
        });

        return new UsageStats(d, num(t, "users"), num(t, "active_users"), num(t, "documents"), num(t, "conversations"),
                num(t, "questions"), num(t, "answers"), num(t, "shared"), helpful, notHelpful, satisfaction,
                perDay, answerTypes, models, topDocuments, negative);
    }

    private List<LabelCount> labelCounts(String sql) {
        return jdbc.query(sql, (rs, i) -> new LabelCount(rs.getString("label"), rs.getLong("n")));
    }

    private static long num(Map<String, Object> row, String key) {
        Object v = row.get(key);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    static String excerpt(String text) {
        if (text == null) {
            return null;
        }
        String t = text.strip().replaceAll("\\s+", " ");
        return t.length() <= EXCERPT ? t : t.substring(0, EXCERPT - 1).strip() + "…";
    }
}
