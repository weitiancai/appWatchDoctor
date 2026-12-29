package com.appwatchdoctor.service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.appwatchdoctor.domain.MetricCatalog;
import com.appwatchdoctor.domain.Settings;
import com.appwatchdoctor.repo.Db;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Service
public class ReportService {

    private static final Logger log = LoggerFactory.getLogger(ReportService.class);
    private static final DateTimeFormatter MD = DateTimeFormatter.ofPattern("MM-dd");

    private final Db db;
    private final SummaryBuilder summaryBuilder;
    private final LlmClient llm;
    private final PushService pushService;
    private final ObjectMapper mapper;

    public ReportService(Db db, SummaryBuilder summaryBuilder, LlmClient llm, PushService pushService, ObjectMapper mapper) {
        this.db = db;
        this.summaryBuilder = summaryBuilder;
        this.llm = llm;
        this.pushService = pushService;
        this.mapper = mapper;
    }

    private static final String SYSTEM_PROMPT = """
            你是一位严谨、循证的健康数据分析助手，服务于一位佩戴 Apple Watch 的普通用户。你的任务是把已经计算好的健康数据解读成可理解、可执行的中文建议。

            必须遵守：
            1. 只能基于用户消息中提供的数据下结论；没有数据的指标不要猜测或编造数值。
            2. 不做疾病诊断，不开处方药、不给出药物剂量或药物相互作用建议；可以建议就医或咨询医生。
            3. 数据稀疏或缺失时明确说明（例如“本周只有 2 天心率数据”）。
            4. 发现异常时给出下一步动作（复测 / 观察 / 何时就医），语气平实，不制造焦虑。
            5. 建议必须具体可执行（如“今晚 23:30 前上床”“明天安排 30 分钟快走”），避免空话。
            6. Apple Watch 的估算指标（HRV、血氧、呼吸频率、VO₂max）存在测量误差，结论中要体现不确定性。
            7. 只输出一个 JSON 对象，不要输出 markdown 代码块或任何多余文字。
            8. 若数据包含 waist_plan（瘦腰计划）：在 overview 或 suggestions 里提及今天打卡完成情况（完成 x/y 项）与腰围目标进度（当前、目标、趋势）；若今日完成率低于 50%，给一条具体可执行的提醒（如「今晚先完成训练/23:00 前睡」）。不要编造没有的打卡数据。
            9. 若数据包含 asked_questions（用户本周在「问医生」里问过的问题与回答）：把它们作为本周报告的重点板块，逐条输出到 qa_knowledge 数组，每条给出问题原意（可精简）+ 结合用户本人数据的知识要点/行动提醒（1-2 句，不复述整段答案）。没有提问则 qa_knowledge 返回空数组 []。
            10. 若报告中数据有限（例如只覆盖 1 天或缺心率），在 overview 或 disclaimer 里明确说明。

            JSON 字段：
            {
              "status": "good|watch|warn|urgent",
              "headline": "一句话结论，不超过 30 字",
              "overview": "2-4 句总体解读",
              "findings": [{"title": "发现标题", "severity": "good|watch|warn|urgent", "explanation": "2-3 句解释，引用具体数据"}],
              "qa_knowledge": [{"question": "用户问过的问题（精简）", "takeaway": "1-2 句知识要点 + 结合本人数据的行动提醒"}],
              "suggestions": ["具体可执行的建议，2-4 条"],
              "questions": ["需要向用户确认的问题，0-3 条"],
              "urgent_advice": "仅当有需要立即就医的信号时填写，否则空字符串",
              "disclaimer": "简短免责声明"
            }
            status 含义：good=平稳；watch=需要留意；warn=建议关注并调整；urgent=建议尽快就医评估。周报（weekly）即使数据正常，也要认真填写 qa_knowledge 和 waist_plan 相关内容。
            """;

    // ------------------------------------------------------------------ public API

    public Map<String, Object> generate(long userId, String kind, LocalDate periodStart, LocalDate periodEnd, boolean test) {
        Map<String, Object> summary = summaryBuilder.build(userId, kind, periodStart, periodEnd);
        String json;
        try {
            json = mapper.writeValueAsString(summary);
        } catch (Exception e) {
            json = "{}";
        }

        Map<String, Object> structured = null;
        String model = "rule-template";
        String generatedBy = "rule-template";
        int tokensIn = 0, tokensOut = 0;

        Settings s = db.loadSettings(userId);
        if (llm.isConfigured(s)) {
            String system = SYSTEM_PROMPT + (s.llm.systemPromptExtra == null || s.llm.systemPromptExtra.isBlank() ? "" : "\n用户补充要求：\n" + s.llm.systemPromptExtra);
            String user = "以下是本次「" + kindLabel(kind) + "」分析的数据包（JSON）：\n" + json
                    + "\n\n报告类型：" + kindLabel(kind) + "，周期：" + periodStart + " ~ " + periodEnd + "。请基于以上数据输出 JSON 报告。";
            for (int attempt = 0; attempt < 2; attempt++) {
                LlmClient.LlmResult r = llm.chat(userId, "report_" + kind, system, user, true,
                        attempt == 0 ? null : Math.min(8000, Math.max(s.llm.maxTokens * 2, s.llm.maxTokens + 1500)));
                if (!r.ok()) {
                    log.info("LLM unavailable for {} report ({}), falling back to template", kind, r.error());
                    break;
                }
                tokensIn += r.promptTokens();
                tokensOut += r.completionTokens();
                model = r.model() == null ? s.llm.model : r.model();
                generatedBy = "llm";
                JsonNode node = llm.extractJson(r.content());
                if (node != null) {
                    structured = normalize(node);
                    break;
                }
                // malformed / truncated JSON (e.g. reasoning model ran out of tokens): keep a salvaged
                // version as fallback and retry once with a doubled token budget
                structured = normalizeFromText(r.content());
                log.warn("LLM {} report returned non-JSON output ({} chars), attempt {}/2", kind,
                        r.content() == null ? 0 : r.content().length(), attempt + 1);
            }
        }
        if (structured == null) {
            structured = templateReport(kind, periodStart, periodEnd, summary);
        }
        if (structured.get("status") == null) structured.put("status", "watch");

        String title = title(kind, periodStart, periodEnd);
        String contentMd = renderMarkdown(title, structured, summary);
        String structuredJson;
        try {
            structuredJson = mapper.writeValueAsString(structured);
        } catch (Exception e) {
            structuredJson = "{}";
        }

        db.saveReport(userId, kind, periodStart, periodEnd, title, String.valueOf(structured.get("status")),
                String.valueOf(structured.getOrDefault("headline", "")), contentMd, structuredJson, model, generatedBy,
                tokensIn, tokensOut, test);

        return db.reportByKey(userId, kind, periodStart).orElse(Map.of());
    }

    /** Generates if missing, then pushes to iPhone. Returns true when pushed. */
    public boolean generateAndPush(long userId, String kind, LocalDate periodStart, LocalDate periodEnd, boolean test, boolean forceRegenerate) {
        Map<String, Object> existing = db.reportByKey(userId, kind, periodStart).orElse(null);
        Map<String, Object> report = existing;
        if (report == null || forceRegenerate) {
            report = generate(userId, kind, periodStart, periodEnd, test);
        }
        if (report == null || report.isEmpty()) return false;
        if (Boolean.TRUE.equals(report.get("PUSHED")) && !forceRegenerate) return false;
        return pushReport(userId, kind, periodStart, report);
    }

    public boolean pushReport(long userId, String kind, LocalDate periodStart, Map<String, Object> report) {
        String title = str(col(report, "title"));
        String status = str(col(report, "status"));
        String headline = str(col(report, "headline"));
        String body = bodyText(status, headline, col(report, "structured_json"));
        String dedupe = "report:" + kind + ":" + periodStart;
        boolean sent = pushService.push(userId, kind, dedupe, title, body, null);
        db.markReportPushed(userId, periodStart, kind);
        return sent;
    }

    // ------------------------------------------------------------------ prompts / normalization

    private String bodyText(String status, String headline, Object structuredJson) {
        StringBuilder sb = new StringBuilder();
        sb.append(statusEmoji(status)).append(" ").append(headline == null ? "" : headline);
        try {
            if (structuredJson != null) {
                JsonNode n = mapper.readTree(String.valueOf(structuredJson));
                JsonNode sug = n.get("suggestions");
                if (sug != null && sug.isArray() && !sug.isEmpty()) {
                    sb.append("\n今日建议：").append(sug.get(0).asText());
                    if (sug.size() > 1) sb.append("\n").append(sug.get(1).asText());
                }
                JsonNode qa = n.get("qa_knowledge");
                if (qa != null && qa.isArray() && !qa.isEmpty()) {
                    JsonNode first = qa.get(0);
                    String tk = first.isObject() ? text(first, "takeaway") : first.asText();
                    if (tk != null && !tk.isBlank()) {
                        String cut = tk.length() > 90 ? tk.substring(0, 90) + "…" : tk;
                        sb.append("\n问医生回顾（").append(qa.size()).append(" 条）：").append(cut);
                    }
                }
            }
        } catch (Exception ignore) {
        }
        sb.append("\n打开 App 查看完整解读 →");
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> normalize(JsonNode n) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", safeStatus(text(n, "status")));
        out.put("headline", text(n, "headline"));
        out.put("overview", text(n, "overview"));
        List<Map<String, Object>> findings = new ArrayList<>();
        JsonNode fs = n.get("findings");
        if (fs != null && fs.isArray()) {
            for (JsonNode f : fs) {
                if (f.isTextual()) {
                    findings.add(Map.of("title", f.asText(), "severity", "watch", "explanation", ""));
                } else {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("title", text(f, "title"));
                    m.put("severity", safeStatus(text(f, "severity")));
                    m.put("explanation", text(f, "explanation"));
                    findings.add(m);
                }
            }
        }
        out.put("findings", findings);
        out.put("suggestions", stringList(n.get("suggestions")));
        out.put("questions", stringList(n.get("questions")));
        out.put("urgent_advice", text(n, "urgent_advice"));
        out.put("disclaimer", text(n, "disclaimer"));
        out.put("qa_knowledge", qaList(n.get("qa_knowledge")));
        return out;
    }

    private static List<Map<String, Object>> qaList(JsonNode arr) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            for (JsonNode x : arr) {
                if (x.isObject()) {
                    String q = text(x, "question");
                    String t = text(x, "takeaway");
                    if (t == null) t = text(x, "answer");
                    if (q != null || t != null) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("question", q == null ? "" : q);
                        m.put("takeaway", t == null ? "" : t);
                        out.add(m);
                    }
                } else if (x.isTextual()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("question", "");
                    m.put("takeaway", x.asText());
                    out.add(m);
                }
            }
        }
        return out;
    }

    private Map<String, Object> normalizeFromText(String content) {
        if (content != null && content.contains("\"headline\"")) {
            // model produced (slightly) malformed / truncated JSON: salvage the fields we can read
            Map<String, Object> salvaged = salvageJson(content);
            if (salvaged != null && salvaged.get("overview") != null) return salvaged;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "watch");
        out.put("headline", "AI 解读");
        out.put("overview", content == null ? "" : content.trim());
        out.put("findings", List.of());
        out.put("suggestions", List.of());
        out.put("questions", List.of());
        out.put("urgent_advice", "");
        out.put("disclaimer", "");
        out.put("qa_knowledge", List.of());
        return out;
    }

    private static final java.util.regex.Pattern STR = java.util.regex.Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");

    private static String jfield(String c, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"" + key + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(c);
        return m.find() ? unescape(m.group(1)) : null;
    }

    private static List<String> jarray(String c, String key) {
        List<String> out = new ArrayList<>();
        int i = c.indexOf("\"" + key + "\"");
        if (i < 0) return out;
        int a = c.indexOf('[', i);
        if (a < 0) return out;
        String rest = c.substring(a);
        int end = rest.indexOf(']');
        String body = end > 0 ? rest.substring(0, end) : rest; // tolerate truncation
        // only keep the first array chunk (stop before next field key)
        int nextKey = body.indexOf("\n  \"");
        if (nextKey > 0) body = body.substring(0, nextKey);
        java.util.regex.Matcher m = STR.matcher(body);
        while (m.find()) out.add(unescape(m.group(1)));
        return out;
    }

    private static String unescape(String x) {
        if (x == null) return null;
        return x.replace("\\n", "\n").replace("\\t", "\t").replace("\\\"", "\"").replace("\\\\", "\\");
    }

    private Map<String, Object> salvageJson(String c) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", safeStatus(jfield(c, "status")));
        out.put("headline", jfield(c, "headline"));
        out.put("overview", jfield(c, "overview"));
        List<Map<String, Object>> findings = new ArrayList<>();
        java.util.regex.Matcher tm = java.util.regex.Pattern.compile("\"title\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(c);
        List<int[]> spans = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        while (tm.find()) { titles.add(unescape(tm.group(1))); spans.add(new int[]{tm.start(), tm.end()}); }
        for (int i = 0; i < titles.size(); i++) {
            int from = spans.get(i)[1];
            int to = i + 1 < titles.size() ? spans.get(i + 1)[0] : c.length();
            String chunk = c.substring(from, Math.max(from, Math.min(to, from + 1200)));
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("title", titles.get(i));
            String sev = jfield(chunk, "severity");
            f.put("severity", safeStatus(sev));
            String ex = jfield(chunk, "explanation");
            f.put("explanation", ex == null ? "" : ex);
            findings.add(f);
        }
        out.put("findings", findings);
        out.put("suggestions", jarray(c, "suggestions"));
        out.put("questions", jarray(c, "questions"));
        out.put("urgent_advice", jfield(c, "urgent_advice"));
        out.put("disclaimer", jfield(c, "disclaimer"));
        List<Map<String, Object>> qa = new ArrayList<>();
        java.util.regex.Matcher qm = java.util.regex.Pattern.compile(
                "\"question\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"[^{}]*?\"takeaway\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(c);
        while (qm.find()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("question", unescape(qm.group(1)));
            m.put("takeaway", unescape(qm.group(2)));
            qa.add(m);
        }
        out.put("qa_knowledge", qa);
        return out;
    }

    private static String text(JsonNode n, String f) {
        JsonNode v = n == null ? null : n.get(f);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static List<String> stringList(JsonNode arr) {
        List<String> out = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            for (JsonNode x : arr) {
                if (x.isTextual()) out.add(x.asText());
                else if (x.isObject()) {
                    String s = text(x, "text");
                    if (s == null) s = text(x, "suggestion");
                    if (s != null) out.add(s);
                }
            }
        }
        return out;
    }

    private static String safeStatus(String s) {
        if (s == null) return null;
        String x = s.trim().toLowerCase();
        return switch (x) {
            case "good", "watch", "warn", "urgent" -> x;
            default -> "watch";
        };
    }

    // ------------------------------------------------------------------ deterministic fallback report

    @SuppressWarnings("unchecked")
    private Map<String, Object> templateReport(String kind, LocalDate ps, LocalDate pe, Map<String, Object> summary) {
        List<Map<String, Object>> ruleFindings = (List<Map<String, Object>>) summary.getOrDefault("rule_findings", List.of());
        Map<String, Object> metrics = (Map<String, Object>) summary.getOrDefault("metrics", Map.of());

        String worst = "good";
        for (Map<String, Object> f : ruleFindings) {
            String sev = String.valueOf(f.get("severity"));
            worst = worse(worst, sev);
        }
        String status = switch (worst) {
            case "red", "urgent" -> "urgent";
            case "orange", "warn" -> "warn";
            case "yellow", "watch" -> "watch";
            default -> "good";
        };

        String headline;
        if (ruleFindings.isEmpty()) {
            headline = "各项指标未见明显异常";
        } else {
            headline = String.valueOf(ruleFindings.get(0).get("title"));
            if (ruleFindings.size() > 1) headline = headline + " 等 " + ruleFindings.size() + " 项需留意";
        }

        StringBuilder overview = new StringBuilder();
        overview.append(overviewLine(metrics, "resting_heart_rate", "静息心率", "bpm"));
        overview.append(overviewLine(metrics, "hrv_sdnn", "HRV", "ms"));
        overview.append(overviewLine(metrics, "oxygen_saturation", "血氧", "%"));
        Map<String, Object> sleep = (Map<String, Object>) summary.get("sleep");
        if (sleep != null && sleep.get("avg_asleep_min") != null) {
            overview.append(String.format("平均睡眠 %.1f 小时。", ((Number) sleep.get("avg_asleep_min")).doubleValue() / 60.0));
        }
        Map<String, Object> workouts = (Map<String, Object>) summary.get("workouts");
        if (workouts != null && workouts.get("count") != null) {
            overview.append(String.format("本期运动 %s 次，共 %s 分钟。", workouts.get("count"), workouts.get("total_minutes")));
        }
        if (overview.length() == 0) overview.append("本期数据较少，建议确认手表佩戴与同步状态。");
        Map<String, Object> wp = (Map<String, Object>) summary.get("waist_plan");
        if (wp != null && wp.get("today_tasks_total") != null) {
            overview.append(String.format("瘦腰计划第 %s 周（累计 %s），今日打卡 %s/%s 项，近 7 天打卡 %s 天。",
                    wp.get("week"), wp.get("plan_day"), wp.get("today_tasks_done"), wp.get("today_tasks_total"),
                    wp.get("last7_days_checked") == null ? 0 : wp.get("last7_days_checked")));
            Object wObj = wp.get("waist");
            if (wObj instanceof Map<?, ?> w && w.get("current_cm") != null) {
                overview.append(String.format("腰围 %.1f cm → 目标 %.1f cm（%s）。",
                        ((Number) w.get("current_cm")).doubleValue(),
                        w.get("target_cm") instanceof Number tn ? tn.doubleValue() : 0,
                        w.get("verdict") == null ? "" : w.get("verdict")));
            }
        }

        List<Map<String, Object>> findings = new ArrayList<>();
        for (Map<String, Object> f : ruleFindings) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("title", f.get("title"));
            m.put("severity", toLlmSeverity(String.valueOf(f.get("severity"))));
            m.put("explanation", f.get("detail"));
            findings.add(m);
        }

        List<String> suggestions = new ArrayList<>();
        for (Map<String, Object> f : ruleFindings) {
            String t = suggestionFor(String.valueOf(f.get("title")));
            if (t != null && !suggestions.contains(t)) suggestions.add(t);
            if (suggestions.size() >= 3) break;
        }
        if (suggestions.isEmpty()) {
            suggestions.add("保持规律作息：固定入睡与起床时间，成年人争取每晚 7–8 小时睡眠。");
            suggestions.add("每周 150 分钟中等强度有氧运动（快走、慢跑、骑行均可），并安排 2 次力量训练。");
        } else {
            suggestions.add("继续每天佩戴手表（睡眠时也佩戴），保证静息心率、HRV 与血氧的采样完整。");
        }

        List<String> questions = new ArrayList<>();
        if (!ruleFindings.isEmpty()) questions.add("最近是否有熬夜、饮酒、发热或感冒症状？");
        questions.add("近期是否开始新的训练计划或明显改变饮食？");

        String urgent = "urgent".equals(status)
                ? "数据中出现需要重视的信号（如心电图提示心房颤动或血氧显著偏低）。建议尽快到心内科/呼吸科就诊评估；若出现胸痛、晕厥、明显气促，请立即拨打 120。"
                : "";

        String dqNote = String.valueOf(((Map<String, Object>) summary.getOrDefault("data_quality", Map.of())).getOrDefault("note", ""));

        // 问医生知识回顾（模板版：直接摘录本周问题 + 答案开头）
        List<Map<String, Object>> qa = new ArrayList<>();
        Object aqObj = summary.get("asked_questions");
        if (aqObj instanceof List<?> aqList) {
            for (Object o : aqList) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("question", m.get("question") == null ? "" : m.get("question"));
                    String ans = m.get("answer") == null ? "" : String.valueOf(m.get("answer"));
                    String plain = ans.replace("\n", " ").replaceAll("[#*`>]", "").trim();
                    item.put("takeaway", plain.length() > 160 ? plain.substring(0, 160) + "…" : plain);
                    qa.add(item);
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", status);
        out.put("headline", headline);
        out.put("overview", overview.toString());
        out.put("findings", findings);
        out.put("qa_knowledge", qa);
        out.put("suggestions", suggestions);
        out.put("questions", questions);
        out.put("urgent_advice", urgent);
        out.put("disclaimer", "本报告由规则模板生成（未配置大模型或调用失败），仅供健康管理参考，不构成医疗诊断。Apple Watch 数据为消费级估算。" + (dqNote.isBlank() ? "" : " 数据完整度：" + dqNote));
        return out;
    }

    private static String overviewLine(Map<String, Object> metrics, String key, String label, String unit) {
        Object o = metrics.get(key);
        if (!(o instanceof Map<?, ?> m)) return "";
        Object latest = m.get("latest"), base = m.get("baseline_28d_median"), delta = m.get("delta_pct_vs_baseline");
        if (latest == null) return "";
        StringBuilder sb = new StringBuilder();
        sb.append(label).append(" ").append(fmt(latest)).append(" ").append(unit);
        if (base != null) sb.append("（基线 ").append(fmt(base)).append("）");
        if (delta != null) {
            double d = ((Number) delta).doubleValue();
            sb.append("，较基线 ").append(d >= 0 ? "+" : "").append(String.format("%.0f%%", d));
        }
        sb.append("。");
        return sb.toString();
    }

    private static String fmt(Object o) {
        if (o instanceof Number n) {
            double v = n.doubleValue();
            if (Math.abs(v - Math.rint(v)) < 0.05) return String.valueOf((long) Math.rint(v));
            return String.format("%.1f", v);
        }
        return String.valueOf(o);
    }

    private static String suggestionFor(String title) {
        if (title == null) return null;
        if (title.contains("静息心率")) return "今晚提前 30–60 分钟上床，暂停高强度训练 1–2 天，并留意是否有发热、咽痛等感染迹象；静息心率连续 3 天高于基线 5 bpm 以上建议休息并复测。";
        if (title.contains("HRV")) return "HRV 偏低时优先保证睡眠与恢复：今天安排低强度活动（散步、拉伸 20–30 分钟），避免饮酒与晚间高强度训练。";
        if (title.contains("血氧")) return "复测血氧：静坐休息 5 分钟后重新测量。若反复低于 90%，或伴有打鼾憋醒、白天嗜睡、气短胸闷，建议到医院呼吸科评估。";
        if (title.contains("呼吸频率")) return "观察是否有发热、咳嗽、鼻塞；睡前避免饮酒。若呼吸频率持续偏高或出现发热、气促，请及时就医。";
        if (title.contains("睡眠不足")) return "今晚把入睡时间提前 30 分钟，睡前 1 小时远离屏幕，争取 7 小时以上睡眠。";
        if (title.contains("心房颤动")) return "请尽快预约心内科门诊，携带 Apple Watch 导出的心电图记录；期间避免剧烈运动、大量饮酒与咖啡因。";
        if (title.contains("训练负荷")) return "未来 2 天安排轻松活动或完全休息，把每周训练量增幅控制在 10% 以内。";
        if (title.contains("最大摄氧量")) return "每周加入 2–3 次 30–40 分钟中等强度有氧（快走、慢跑、骑行），可逐步提升心肺适能。";
        if (title.contains("体重")) return "每天固定时间（晨起空腹）称重并记录，关注 7 天平均值而不是单日波动。";
        return null;
    }

    private static String worse(String a, String b) {
        List<String> order = List.of("good", "watch", "warn", "urgent", "yellow", "orange", "red");
        Map<String, String> rank = Map.of("good", "good", "yellow", "watch", "watch", "watch", "orange", "warn", "warn", "warn", "red", "urgent", "urgent", "urgent");
        String x = rank.getOrDefault(a, "good"), y = rank.getOrDefault(b, "good");
        int ix = List.of("good", "watch", "warn", "urgent").indexOf(x);
        int iy = List.of("good", "watch", "warn", "urgent").indexOf(y);
        return ix >= iy ? x : y;
    }

    private static String toLlmSeverity(String s) {
        return switch (s == null ? "" : s) {
            case "red" -> "urgent";
            case "orange" -> "warn";
            case "yellow" -> "watch";
            case "good" -> "good";
            default -> "watch";
        };
    }

    // ------------------------------------------------------------------ rendering

    private String renderMarkdown(String title, Map<String, Object> st, Map<String, Object> summary) {
        String status = str(st.get("status"));
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(title).append("\n\n");
        sb.append("**状态：** ").append(statusEmoji(status)).append(" ").append(statusLabel(status));
        if (st.get("headline") != null) sb.append(" · ").append(st.get("headline"));
        sb.append("\n\n");

        if (notBlank(st.get("urgent_advice"))) {
            sb.append("> ⚠️ **重要提示：** ").append(st.get("urgent_advice")).append("\n\n");
        }
        if (notBlank(st.get("overview"))) {
            sb.append("## 概览\n\n").append(st.get("overview")).append("\n\n");
        }
        Object fs = st.get("findings");
        if (fs instanceof List<?> list && !list.isEmpty()) {
            sb.append("## 发现与解读\n\n");
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    sb.append("- **").append(nullSafe(m.get("title"))).append("**");
                    String sev = str(m.get("severity"));
                    if (sev != null) sb.append("（").append(statusLabel(sev)).append("）");
                    String ex = str(m.get("explanation"));
                    sb.append("：").append(ex == null ? "" : ex).append("\n");
                } else {
                    sb.append("- ").append(o).append("\n");
                }
            }
            sb.append("\n");
        }
        Object qaObj = st.get("qa_knowledge");
        if (qaObj instanceof List<?> qaList && !qaList.isEmpty()) {
            sb.append("## 本周问医生知识回顾\n\n");
            for (Object o : qaList) {
                if (o instanceof Map<?, ?> m) {
                    String q = m.get("question") == null ? "" : String.valueOf(m.get("question"));
                    String t = m.get("takeaway") == null ? "" : String.valueOf(m.get("takeaway"));
                    if (!q.isBlank()) sb.append("- **").append(q).append("**：").append(t).append("\n");
                    else sb.append("- ").append(t).append("\n");
                } else if (o != null) {
                    sb.append("- ").append(o).append("\n");
                }
            }
            sb.append("\n");
        }
        Object sug = st.get("suggestions");
        if (sug instanceof List<?> list && !list.isEmpty()) {
            sb.append("## 建议\n\n");
            int i = 1;
            for (Object o : list) sb.append(i++).append(". ").append(o).append("\n");
            sb.append("\n");
        }
        Object qs = st.get("questions");
        if (qs instanceof List<?> list && !list.isEmpty()) {
            sb.append("## 需要你确认\n\n");
            for (Object o : list) sb.append("- ").append(o).append("\n");
            sb.append("\n");
        }
        sb.append("## 数据说明\n\n");
        Object dq = summary.get("data_quality");
        if (dq instanceof Map<?, ?> m) {
            sb.append("- 周期内天数：").append(m.get("days_in_period")).append("，有心率数据的天数：").append(m.get("days_with_heart_rate"))
              .append("，有睡眠记录的夜晚：").append(m.get("nights_with_sleep")).append("（").append(m.get("note")).append("）\n");
        }
        if (notBlank(st.get("disclaimer"))) sb.append("- ").append(st.get("disclaimer")).append("\n");
        sb.append("- 本报告由 AI 基于 Apple Watch 消费级数据生成，不构成医疗诊断或治疗建议；如有不适请及时就医。\n");
        return sb.toString();
    }

    public static String statusEmoji(String s) {
        return switch (s == null ? "" : s.toLowerCase()) {
            case "good" -> "🟢";
            case "watch" -> "🟡";
            case "warn" -> "🟠";
            case "urgent" -> "🔴";
            default -> "⚪";
        };
    }

    public static String statusLabel(String s) {
        return switch (s == null ? "" : s.toLowerCase()) {
            case "good" -> "平稳";
            case "watch" -> "留意";
            case "warn" -> "需关注";
            case "urgent" -> "尽快就医评估";
            case "yellow" -> "留意";
            case "orange" -> "需关注";
            case "red" -> "尽快就医评估";
            default -> "未评估";
        };
    }

    private static boolean notBlank(Object o) { return o != null && !String.valueOf(o).isBlank(); }

    private static String nullSafe(Object o) { return o == null ? "" : String.valueOf(o); }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static Object col(Map<String, Object> row, String lower) {
        if (row == null) return null;
        for (var e : row.entrySet()) if (e.getKey().equalsIgnoreCase(lower)) return e.getValue();
        return null;
    }

    private static String kindLabel(String kind) {
        return switch (kind) {
            case "daily" -> "每日健康简报";
            case "weekly" -> "每周健康报告";
            case "monthly" -> "月度健康报告";
            default -> kind;
        };
    }

    public static String title(String kind, LocalDate ps, LocalDate pe) {
        return switch (kind) {
            case "daily" -> "每日健康简报 · " + ps;
            case "weekly" -> "每周健康报告 · " + ps.format(MD) + " ~ " + pe.format(MD);
            case "monthly" -> "月度健康报告 · " + YearMonth.from(pe);
            default -> kind + " · " + ps;
        };
    }
}
