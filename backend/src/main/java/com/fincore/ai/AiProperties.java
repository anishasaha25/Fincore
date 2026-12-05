package com.fincore.ai;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for the optional AI features. The provider is any OpenAI-compatible chat API; the
 * default is Groq's free tier. With no API key every AI feature switches off and the rest of
 * FinCore behaves exactly as before.
 */
@ConfigurationProperties(prefix = "fincore.ai")
public record AiProperties(String providerName, String baseUrl, String apiKey, String chatModel, String fastModel,
                           String reasoningEffort, Duration timeout, int dailyRequestsPerUser, int dailyRequestsTotal,
                           int categorizeBatchSize) {
    public AiProperties {
        if (providerName == null || providerName.isBlank()) providerName = "Groq";
        if (baseUrl == null || baseUrl.isBlank()) baseUrl = "https://api.groq.com/openai/v1";
        if (baseUrl.endsWith("/")) baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        if (chatModel == null || chatModel.isBlank()) chatModel = "openai/gpt-oss-120b";
        if (fastModel == null || fastModel.isBlank()) fastModel = "openai/gpt-oss-20b";
        if (timeout == null) timeout = Duration.ofSeconds(30);
        if (dailyRequestsPerUser <= 0) dailyRequestsPerUser = 25;
        if (dailyRequestsTotal <= 0) dailyRequestsTotal = 800;
        if (categorizeBatchSize <= 0) categorizeBatchSize = 40;
    }

    public boolean hasKey() { return apiKey != null && !apiKey.isBlank(); }
}
