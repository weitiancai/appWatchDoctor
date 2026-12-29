package com.appwatchdoctor.service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.appwatchdoctor.domain.Settings;
import com.appwatchdoctor.repo.Db;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Push channel: Bark (iPhone). Configurable from the web UI. */
@Service
public class PushService {

    private static final Logger log = LoggerFactory.getLogger(PushService.class);

    private final Db db;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

    public PushService(Db db) {
        this.db = db;
    }

    public boolean isConfigured(Settings s) {
        return s != null && s.push != null && s.push.enabled && s.push.barkBaseUrl != null && !s.push.barkBaseUrl.isBlank();
    }

    /** Generic push with dedupe; returns true when actually sent. */
    public boolean push(long userId, String kind, String dedupeKey, String title, String body, String clickUrl) {
        Settings s = db.loadSettings(userId);
        if (!isConfigured(s)) return false;
        if (!db.insertAlert(userId, kind, dedupeKey, title, truncate(body, 1900), "pending", null)) return false;
        try {
            String err = sendBark(s, title, truncate(body, 600), clickUrl);
            if (err == null) {
                db.updateAlertStatus(userId, dedupeKey, "sent", null);
                return true;
            }
            db.updateAlertStatus(userId, dedupeKey, "failed", truncate(err, 480));
            return false;
        } catch (Exception e) {
            db.updateAlertStatus(userId, dedupeKey, "failed", truncate(String.valueOf(e.getMessage()), 480));
            return false;
        }
    }

    /** Always sends (unique dedupe key) — used by the manual "推送" button on a report. */
    public boolean pushForce(long userId, String kind, String title, String body, String clickUrl) {
        Settings s = db.loadSettings(userId);
        if (!isConfigured(s)) return false;
        String key = kind + ":" + System.currentTimeMillis();
        db.insertAlert(userId, kind, key, truncate(title, 250), truncate(body, 1900), "pending", null);
        try {
            String err = sendBark(s, title, truncate(body, 600), clickUrl);
            db.updateAlertStatus(userId, key, err == null ? "sent" : "failed", err);
            return err == null;
        } catch (Exception e) {
            db.updateAlertStatus(userId, key, "failed", truncate(String.valueOf(e.getMessage()), 480));
            return false;
        }
    }

    public void pushAnomaly(long userId, LocalDate day, RuleEngine.Finding f) {
        String title = ("red".equals(f.severity()) ? "🔴 " : "🟠 ") + f.title();
        Long ts = System.currentTimeMillis();
        push(userId, "anomaly", "anomaly:" + day + ":" + f.ruleId(), title, f.detail(), null);
    }

    /** Always sends (unique dedupe key), used by the "test push" button. */
    public String test(long userId) {
        Settings s = db.loadSettings(userId);
        if (!isConfigured(s)) return "未配置 Bark 地址或推送未开启";
        String key = "test:" + System.currentTimeMillis();
        db.insertAlert(userId, "test", key, "Apple Watch 医生 · 测试推送", "推送通道正常 ✅", "pending", null);
        String err;
        try {
            err = sendBark(s, "Apple Watch 医生 · 测试推送", "推送通道正常 ✅ 每天早上给你一份身体简报。", s.push.clickUrl);
        } catch (Exception e) {
            err = String.valueOf(e.getMessage());
        }
        db.updateAlertStatus(userId, key, err == null ? "sent" : "failed", err);
        return err == null ? "ok" : err;
    }

    /** @return null on success, error message otherwise */
    private String sendBark(Settings s, String title, String body, String clickUrl) throws Exception {
        String base = s.push.barkBaseUrl.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        StringBuilder url = new StringBuilder(base)
                .append("/").append(enc(title))
                .append("/").append(enc(body));
        StringBuilder q = new StringBuilder();
        addParam(q, "group", s.push.group);
        addParam(q, "sound", s.push.sound);
        addParam(q, "level", s.push.level);
        addParam(q, "icon", s.push.icon);
        String link = (clickUrl != null && !clickUrl.isBlank()) ? clickUrl : s.push.clickUrl;
        addParam(q, "url", link);
        addParam(q, "isArchive", "1");
        if (q.length() > 0) url.append("?").append(q);
        if (url.length() > 3500) return "Bark URL 过长（内容太长）";

        HttpRequest req = HttpRequest.newBuilder(URI.create(url.toString()))
                .timeout(Duration.ofSeconds(12))
                .header("User-Agent", "appwatchdoctor/1.0")
                .GET().build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() / 100 != 2) return "HTTP " + res.statusCode() + " " + truncate(res.body(), 200);
        try {
            JsonNode n = mapper.readTree(res.body());
            if (n.has("code") && n.get("code").asInt() != 200) return "bark: " + res.body();
        } catch (Exception ignore) {
        }
        log.info("bark push sent: {}", truncate(title, 60));
        return null;
    }

    private static void addParam(StringBuilder q, String k, String v) {
        if (v == null || v.isBlank()) return;
        if (q.length() > 0) q.append("&");
        q.append(k).append("=").append(enc(v));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    public java.util.List<Map<String, Object>> recentAlerts(long userId, int limit) {
        return db.alerts(userId, limit);
    }
}
