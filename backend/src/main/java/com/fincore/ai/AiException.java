package com.fincore.ai;

import com.fincore.common.ApiException;
import org.springframework.http.HttpStatus;

/** Why an AI feature couldn't answer. Each detail is written for the person who sees it. */
public class AiException extends ApiException {
    AiException(HttpStatus status, String code, String detail) { super(status, code, detail); }

    public static AiException disabled() {
        return new AiException(HttpStatus.SERVICE_UNAVAILABLE, "ai-disabled",
                "AI features are turned off. Add a GROQ_API_KEY to .env and restart FinCore to turn them on.");
    }
    public static AiException quota(String detail) { return new AiException(HttpStatus.TOO_MANY_REQUESTS, "ai-quota", detail); }
    public static AiException busy(String detail) { return new AiException(HttpStatus.SERVICE_UNAVAILABLE, "ai-busy", detail); }
    public static AiException misconfigured(String detail) { return new AiException(HttpStatus.SERVICE_UNAVAILABLE, "ai-misconfigured", detail); }
    public static AiException failed(String detail) { return new AiException(HttpStatus.BAD_GATEWAY, "ai-failed", detail); }

    /** Configuration problems won't fix themselves; quota and outages usually do. */
    public boolean isConfiguration() { return "ai-misconfigured".equals(code()) || "ai-disabled".equals(code()); }
}
