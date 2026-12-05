package com.fincore.ai;

import com.fincore.banking.BankingProperties;
import java.time.LocalDate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Daily request budget. The provider's free tier caps requests per day, so FinCore keeps its own
 * count: a ceiling for the whole app, and a fair share per person for interactive features.
 * Days follow the business time zone.
 */
@Component
public class AiUsage {
    public enum Feature { ASSISTANT, CATEGORIZE, FRAUD_REVIEW }

    private final JdbcClient jdbc;
    private final AiProperties props;
    private final BankingProperties banking;

    public AiUsage(JdbcClient jdbc, AiProperties props, BankingProperties banking) {
        this.jdbc = jdbc;
        this.props = props;
        this.banking = banking;
    }

    public static String customer(long id) { return "customer:" + id; }
    public static final String SYSTEM = "system";

    LocalDate today() { return LocalDate.now(banking.businessZone()); }

    public int used(String subject, Feature f) {
        return jdbc.sql("SELECT COALESCE(SUM(requests), 0) FROM ai_usage WHERE subject = :s AND day = :d AND feature = :f")
                .param("s", subject).param("d", today()).param("f", f.name()).query(Integer.class).single();
    }

    public int usedToday() {
        return jdbc.sql("SELECT COALESCE(SUM(requests), 0) FROM ai_usage WHERE day = :d").param("d", today()).query(Integer.class).single();
    }

    public boolean appHasRoom() { return usedToday() < props.dailyRequestsTotal(); }

    public int remaining(String subject, Feature f, int limit) { return Math.max(0, limit - used(subject, f)); }

    /** @throws AiException (429) when the app or this person is out of requests for today */
    public void check(String subject, Feature f, int perSubjectLimit) {
        if (!appHasRoom()) {
            throw AiException.quota("FinCore has used today's free AI allowance. It resets at midnight.");
        }
        if (perSubjectLimit > 0 && used(subject, f) >= perSubjectLimit) {
            throw AiException.quota("You've used all " + perSubjectLimit + " of today's AI requests. They reset at midnight.");
        }
    }

    public void record(String subject, Feature f, LlmClient.Completion c) {
        jdbc.sql("""
                INSERT INTO ai_usage (subject, day, feature, requests, prompt_tokens, completion_tokens)
                VALUES (:s, :d, :f, 1, :p, :c)
                ON CONFLICT (subject, day, feature) DO UPDATE SET
                    requests = ai_usage.requests + 1,
                    prompt_tokens = ai_usage.prompt_tokens + EXCLUDED.prompt_tokens,
                    completion_tokens = ai_usage.completion_tokens + EXCLUDED.completion_tokens
                """)
                .param("s", subject).param("d", today()).param("f", f.name())
                .param("p", c.promptTokens()).param("c", c.completionTokens()).update();
    }
}
