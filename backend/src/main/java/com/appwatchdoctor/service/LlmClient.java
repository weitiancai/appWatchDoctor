package com.appwatchdoctor.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.appwatchdoctor.domain.Settings;
import com.appwatchdoctor.repo.Db;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** OpenAI-compatible chat completion client (DeepSeek / Qwen / OpenAI / OpenRouter...). Cloud only. */
@Service
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);

    public record LlmResult(boolean ok, String content, String model, int promptTokens, int completionTokens, String error, boolean notConfigured) {}

    private final Db db;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public LlmClient(Db db, ObjectMapper mapper) {
        this.db = db;
        this.mapper = mapper;
    }

    public boolean isConfigured(Settings s) {
        return s != null && s.llm != null && s.llm.enabled && s.llm.apiKey != null && !s.llm.apiKey.isBlank()
                && s.llm.baseUrl != null && !s.llm.baseUrl.isBlank() && s.llm.model != null && !s.llm.model.isBlank();
    }

    public LlmResult chat(long userId, String purpose, String systemPrompt, String userPrompt, boolean jsonMode) {
        return chat(userId, purpose, systemPrompt, userPrompt, jsonMode, null);
    }

    /** @param maxTokensOverride when non-null, use it for the first attempt instead of settings.llm.maxTokens */
    public LlmResult chat(long userId, String purpose, String systemPrompt, String userPrompt, boolean jsonMode, Integer maxTokensOverride) {
        Settings s = db.loadSettings(userId);
        if (!isConfigured(s)) {
            return new LlmResult(false, null, s != null && s.llm != null ? s.llm.model : null, 0, 0, "not_configured", true);
        }
        long t0 = System.currentTimeMillis();
        try {
            String base = s.llm.baseUrl.trim();
            while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            String url = base.endsWith("/chat/completions") ? base : base + "/chat/completions";

            ObjectNode body = mapper.createObjectNode();
            body.put("model", s.llm.model);
            body.put("temperature", s.llm.temperature);
            body.put("max_tokens", s.llm.maxTokens);
            body.put("stream", false);
            if (jsonMode) body.putObject("response_format").put("type", "json_object");
            ArrayNode msgs = body.putArray("messages");
            msgs.addObject().put("role", "system").put("content", systemPrompt);
            msgs.addObject().put("role", "user").put("content", userPrompt);

            // Reasoning models on free routers sometimes burn the whole max_tokens budget on reasoning and
            // return an empty content. Retry once with a doubled token budget before giving up.
            JsonNode root = null;
            String content = null;
            int pt = 0, ct = 0;
            String modelName = s.llm.model;
            for (int attempt = 0; attempt < 2; attempt++) {
                int baseTokens = maxTokensOverride != null ? maxTokensOverride : s.llm.maxTokens;
                int mt = attempt == 0 ? baseTokens : Math.min(8000, Math.max(baseTokens * 2, baseTokens + 1500));
                body.put("max_tokens", mt);
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(120))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + s.llm.apiKey.trim())
                        .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8))
                        .build();
                long attStart = System.currentTimeMillis();
                HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
                long latency = System.currentTimeMillis() - attStart;
                if (res.statusCode() / 100 != 2) {
                    String msg = "HTTP " + res.statusCode() + ": " + truncate(res.body(), 300);
                    db.insertUsage(userId, purpose, s.llm.model, 0, 0, latency, false, msg);
                    log.warn("LLM call failed ({}): {}", purpose, msg);
                    return new LlmResult(false, null, s.llm.model, 0, 0, msg, false);
                }
                root = mapper.readTree(res.body());
                content = root.path("choices").path(0).path("message").path("content").asText(null);
                pt += root.path("usage").path("prompt_tokens").asInt(0);
                ct += root.path("usage").path("completion_tokens").asInt(0);
                modelName = root.path("model").asText(s.llm.model);
                db.insertUsage(userId, purpose, modelName, root.path("usage").path("prompt_tokens").asInt(0), root.path("usage").path("completion_tokens").asInt(0), latency, true, null);
                if (content != null && !content.isBlank()) break;
                log.warn("LLM ({}) attempt {} returned empty content (completion_tokens={}), retrying with larger budget", purpose, attempt + 1, ct);
                content = null;
            }
            if (content == null || content.isBlank()) {
                return new LlmResult(false, null, modelName, pt, ct, "empty response", false);
            }
            return new LlmResult(true, content, modelName, pt, ct, null, false);
        } catch (Exception e) {
            long latency = System.currentTimeMillis() - t0;
            String msg = e.getClass().getSimpleName() + ": " + truncate(String.valueOf(e.getMessage()), 300);
            db.insertUsage(userId, purpose, s.llm.model, 0, 0, latency, false, msg);
            log.warn("LLM call error ({}): {}", purpose, msg);
            return new LlmResult(false, null, s.llm.model, 0, 0, msg, false);
        }
    }

    /** Removes markdown code fences and extracts the outermost JSON object. */
    public JsonNode extractJson(String content) {
        if (content == null) return null;
        String c = content.trim();
        if (c.startsWith("```")) {
            int nl = c.indexOf('\n');
            if (nl > 0) c = c.substring(nl + 1);
            if (c.endsWith("```")) c = c.substring(0, c.length() - 3);
            c = c.trim();
        }
        int start = c.indexOf('{');
        int end = c.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return mapper.readTree(c.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }

    public static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** simple list helper for building JSON payloads */
    public static List<String> listOf(String... v) {
        List<String> l = new ArrayList<>();
        for (String x : v) l.add(x);
        return l;
    }

    public Map<String, Object> pingStatus(long userId) {
        Settings s = db.loadSettings(userId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("configured", isConfigured(s));
        m.put("baseUrl", s.llm.baseUrl);
        m.put("model", s.llm.model);
        m.put("hasApiKey", s.llm.apiKey != null && !s.llm.apiKey.isBlank());
        return m;
    }
}
