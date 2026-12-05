package com.fincore.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Calls an OpenAI-compatible {@code /chat/completions} endpoint (Groq by default) in JSON mode.
 * Plain JDK HTTP, no SDK: the request and every failure path are visible here.
 *
 * <p>Logging records status codes and token counts only, never prompts or answers, because
 * both contain customer data.
 */
@Component
public class OpenAiCompatibleClient implements LlmClient {
    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleClient.class);
    private final AiProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public OpenAiCompatibleClient(AiProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    @Override
    public boolean enabled() { return props.hasKey(); }

    @Override
    public String provider() { return props.providerName(); }

    /** The longest a request waits for the provider's per-minute window to reopen before giving up. */
    static final Duration MAX_WAIT = Duration.ofSeconds(15);

    /** Models that refused a strict JSON Schema; they get plain JSON mode from then on. */
    private final Set<String> noStrict = ConcurrentHashMap.newKeySet();

    @Override
    public Completion json(String model, List<Message> messages, int maxTokens) {
        return json(model, messages, maxTokens, null);
    }

    /**
     * Each recovery is tried at most once: a schema the model can't take (drop to JSON mode), an
     * unparsable reply (ask again), and a short rate-limit wait (sleep for the provider's
     * Retry-After, then ask again). Anything else, or a second failure, reaches the caller.
     */
    @Override
    public Completion json(String model, List<Message> messages, int maxTokens, Schema schema) {
        if (!enabled()) throw AiException.disabled();
        boolean strict = schema != null && !noStrict.contains(model);
        boolean askedAgain = false;
        boolean waited = false;
        while (true) {
            try {
                return attempt(model, messages, maxTokens, strict ? schema : null);
            } catch (SchemaRejected e) {
                noStrict.add(model);
                strict = false;
                log.info("model {} doesn't accept a strict JSON schema; using JSON mode", model);
            } catch (InvalidOutput e) {
                if (askedAgain) throw AiException.failed("The AI couldn't put together a valid answer. Try asking another way.");
                askedAgain = true;
            } catch (RateLimited e) {
                if (waited || e.retryAfter == null || e.retryAfter.compareTo(MAX_WAIT) > 0) throw AiException.busy(limitMessage(e.retryAfter));
                waited = true;
                try {
                    Thread.sleep(e.retryAfter.plusMillis(250));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw AiException.busy("The request was interrupted. Try again.");
                }
            }
        }
    }

    /** What to tell the person when the provider's free tier says "not now". */
    static String limitMessage(Duration retryAfter) {
        if (retryAfter == null) return "The free AI allowance is used up for the moment. Try again in a minute.";
        long s = Math.max(1, retryAfter.toSeconds() + (retryAfter.toMillisPart() > 0 ? 1 : 0));
        if (s <= 90) return "The free AI tier allows a few requests a minute. Try again in " + s + " second" + (s == 1 ? "" : "s") + ".";
        long m = (s + 59) / 60;
        return "The free AI allowance is used up for now. Try again in about " + m + " minute" + (m == 1 ? "" : "s") + ".";
    }

    private static final class InvalidOutput extends Exception {}

    private static final class SchemaRejected extends Exception {}

    private static final class RateLimited extends Exception {
        final Duration retryAfter;
        RateLimited(Duration retryAfter) { this.retryAfter = retryAfter; }
    }

    private Completion attempt(String model, List<Message> messages, int maxTokens, Schema schema)
            throws InvalidOutput, SchemaRejected, RateLimited {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", model);
        ArrayNode msgs = body.putArray("messages");
        for (Message m : messages) msgs.addObject().put("role", m.role()).put("content", m.content());
        body.put("temperature", 0.2);
        body.put("max_completion_tokens", maxTokens);
        if (schema != null) {
            // Strict structured output: the provider constrains decoding to the schema, so the reply always parses.
            ObjectNode js = body.putObject("response_format").put("type", "json_schema").putObject("json_schema");
            js.put("name", schema.name()).put("strict", true).set("schema", schema.schema());
        } else {
            body.putObject("response_format").put("type", "json_object");
        }
        if (props.reasoningEffort() != null && !props.reasoningEffort().isBlank()) body.put("reasoning_effort", props.reasoningEffort());

        HttpRequest req = HttpRequest.newBuilder(URI.create(props.baseUrl() + "/chat/completions"))
                .timeout(props.timeout())
                .header("Authorization", "Bearer " + props.apiKey())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        HttpResponse<String> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw AiException.busy("The AI took too long to answer. Try again.");
        } catch (IOException e) {
            log.warn("ai provider unreachable: {}", e.getClass().getSimpleName());
            throw AiException.busy("Couldn't reach the AI service. Check the internet connection and try again.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw AiException.busy("The request was interrupted. Try again.");
        }

        int s = res.statusCode();
        if (s != 200) {
            JsonNode error = errorOf(res.body());
            String code = error.path("code").asText("unknown");
            log.warn("ai provider returned {} ({}) for model {}", s, code, model);
            if (s == 400 && "json_validate_failed".equals(code)) throw new InvalidOutput();
            if (s == 400 && schema != null && mentionsSchema(error.path("message").asText(""))) throw new SchemaRejected();
            if (s == 429) throw new RateLimited(retryAfter(res));
            if (s == 401 || s == 403) throw AiException.misconfigured("The AI service rejected the API key. Check GROQ_API_KEY in .env.");
            if (s == 404) throw AiException.misconfigured("The model " + model + " isn't available from " + props.providerName()
                    + ". Set FINCORE_AI_CHAT_MODEL or FINCORE_AI_FAST_MODEL in .env.");
            if (s == 413) throw AiException.failed("That conversation is too long for the AI. Start a new chat.");
            if (s >= 500) throw AiException.busy("The AI service is having trouble right now. Try again shortly.");
            throw AiException.failed("The AI service couldn't handle that request.");
        }

        JsonNode root;
        try {
            root = mapper.readTree(res.body());
        } catch (IOException e) {
            throw new InvalidOutput();
        }
        String content = root.path("choices").path(0).path("message").path("content").asText("");
        JsonNode json = parseObject(content);
        if (json == null) throw new InvalidOutput();
        JsonNode usage = root.path("usage");
        return new Completion(json, usage.path("prompt_tokens").asInt(0), usage.path("completion_tokens").asInt(0),
                root.path("model").asText(model));
    }

    /** The model's JSON object, tolerating a stray code fence around it. */
    JsonNode parseObject(String content) {
        String s = content.strip();
        if (s.startsWith("```")) {
            int first = s.indexOf('\n');
            int last = s.lastIndexOf("```");
            if (first > 0 && last > first) s = s.substring(first + 1, last).strip();
        }
        try {
            JsonNode n = mapper.readTree(s);
            return n != null && n.isObject() ? n : null;
        } catch (IOException e) {
            return null;
        }
    }

    private JsonNode errorOf(String body) {
        try {
            return mapper.readTree(body).path("error");
        } catch (IOException e) {
            return mapper.createObjectNode();
        }
    }

    private static boolean mentionsSchema(String message) {
        String m = message.toLowerCase(Locale.ROOT);
        return m.contains("json_schema") || m.contains("response_format") || m.contains("structured") || m.contains("strict");
    }

    /** The provider's Retry-After header in seconds (fractions allowed), or null when absent or unreadable. */
    static Duration retryAfter(HttpResponse<?> res) {
        return res.headers().firstValue("retry-after").map(v -> {
            try {
                double secs = Double.parseDouble(v.strip());
                return secs >= 0 ? Duration.ofMillis((long) Math.ceil(secs * 1000)) : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }).orElse(null);
    }
}
