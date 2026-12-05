package com.fincore.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The real HTTP client against a scripted local server: no network, no key, no cost. */
class OpenAiCompatibleClientTest {
    record Reply(int status, String body, String retryAfter) {}

    private final ObjectMapper mapper = new ObjectMapper();
    private final Deque<Reply> script = new ArrayDeque<>();
    private final List<JsonNode> requests = new ArrayList<>();
    private HttpServer server;
    private OpenAiCompatibleClient client;

    private static final List<LlmClient.Message> ASK = List.of(LlmClient.Message.user("hi"));
    private static final LlmClient.Schema SCHEMA = LlmClient.Schema.of("t",
            "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"answer\"],\"properties\":{\"answer\":{\"type\":\"string\"}}}");
    private static final String OK = "{\"model\":\"m\",\"choices\":[{\"message\":{\"content\":\"{\\\"answer\\\":\\\"fine\\\"}\"}}],"
            + "\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":3}}";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            requests.add(mapper.readTree(ex.getRequestBody()));
            Reply r = script.removeFirst();
            if (r.retryAfter() != null) ex.getResponseHeaders().add("retry-after", r.retryAfter());
            byte[] b = r.body().getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(r.status(), b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        AiProperties props = new AiProperties("Test", "http://localhost:" + server.getAddress().getPort() + "/v1", "key",
                "m", "m", "low", Duration.ofSeconds(5), 0, 0, 0);
        client = new OpenAiCompatibleClient(props, mapper);
    }

    @AfterEach
    void stop() { server.stop(0); }

    @Test
    @DisplayName("A schema is sent as strict structured output, and the reply and token counts come back")
    void strictSchema() {
        script.add(new Reply(200, OK, null));
        LlmClient.Completion c = client.json("m", ASK, 100, SCHEMA);
        assertThat(c.json().path("answer").asText()).isEqualTo("fine");
        assertThat(c.promptTokens()).isEqualTo(12);
        JsonNode rf = requests.get(0).path("response_format");
        assertThat(rf.path("type").asText()).isEqualTo("json_schema");
        assertThat(rf.path("json_schema").path("strict").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("A model that refuses schemas drops to JSON mode, and stays there for later calls")
    void schemaFallback() {
        script.add(new Reply(400, "{\"error\":{\"code\":\"invalid_request_error\",\"message\":\"response_format json_schema is not supported\"}}", null));
        script.add(new Reply(200, OK, null));
        script.add(new Reply(200, OK, null));
        client.json("m", ASK, 100, SCHEMA);
        client.json("m", ASK, 100, SCHEMA);
        assertThat(requests).extracting(r -> r.path("response_format").path("type").asText())
                .containsExactly("json_schema", "json_object", "json_object");
    }

    @Test
    @DisplayName("A short Retry-After is waited out and the request goes through")
    void shortRateLimitWaits() {
        script.add(new Reply(429, "{\"error\":{\"code\":\"rate_limit_exceeded\"}}", "0.2"));
        script.add(new Reply(200, OK, null));
        assertThat(client.json("m", ASK, 100, SCHEMA).json().path("answer").asText()).isEqualTo("fine");
        assertThat(requests).hasSize(2);
    }

    @Test
    @DisplayName("A long Retry-After fails at once and says how long to wait")
    void longRateLimitExplains() {
        script.add(new Reply(429, "{\"error\":{\"code\":\"rate_limit_exceeded\"}}", "27"));
        assertThatThrownBy(() -> client.json("m", ASK, 100, SCHEMA))
                .isInstanceOfSatisfying(AiException.class, e -> assertThat(e.code()).isEqualTo("ai-busy"))
                .hasMessageContaining("27 seconds");
        assertThat(requests).hasSize(1);
    }

    @Test
    @DisplayName("An unparsable reply is asked once more; a second one is reported, not retried forever")
    void invalidOutputRetriesOnce() {
        String bad = "{\"choices\":[{\"message\":{\"content\":\"not json\"}}]}";
        script.add(new Reply(200, bad, null));
        script.add(new Reply(200, bad, null));
        assertThatThrownBy(() -> client.json("m", ASK, 100, null))
                .isInstanceOfSatisfying(AiException.class, e -> assertThat(e.code()).isEqualTo("ai-failed"));
        assertThat(requests).hasSize(2);
    }

    @Test
    @DisplayName("Wait messages read naturally")
    void limitMessages() {
        assertThat(OpenAiCompatibleClient.limitMessage(Duration.ofMillis(1200))).endsWith("in 2 seconds.");
        assertThat(OpenAiCompatibleClient.limitMessage(Duration.ofSeconds(1))).endsWith("in 1 second.");
        assertThat(OpenAiCompatibleClient.limitMessage(Duration.ofMinutes(9))).endsWith("about 9 minutes.");
        assertThat(OpenAiCompatibleClient.limitMessage(null)).endsWith("in a minute.");
    }
}
