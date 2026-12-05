package com.fincore.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;

/** A chat model that answers with one JSON object. Implementations must not log message content. */
public interface LlmClient {
    record Message(String role, String content) {
        public static Message system(String c) { return new Message("system", c); }
        public static Message user(String c) { return new Message("user", c); }
    }

    record Completion(JsonNode json, int promptTokens, int completionTokens, String model) {}

    boolean enabled();

    String provider();

    /** @throws AiException when the provider is off, out of quota, unreachable or returns unusable output */
    Completion json(String model, List<Message> messages, int maxTokens);

    /**
     * As {@link #json(String, List, int)}, with the reply constrained to a JSON Schema where the
     * model supports strict structured output. Models that don't fall back to plain JSON mode.
     */
    default Completion json(String model, List<Message> messages, int maxTokens, Schema schema) {
        return json(model, messages, maxTokens);
    }

    /** A named JSON Schema for a reply. Strict mode needs every property required and no extras. */
    record Schema(String name, JsonNode schema) {
        private static final ObjectMapper JSON = new ObjectMapper();

        public static Schema of(String name, String json) {
            try {
                return new Schema(name, JSON.readTree(json));
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException("invalid schema " + name, e);
            }
        }
    }
}
