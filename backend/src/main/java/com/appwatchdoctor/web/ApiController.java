package com.appwatchdoctor.web;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.appwatchdoctor.config.DataInitializer;
import com.appwatchdoctor.domain.MetricCatalog;
import com.appwatchdoctor.domain.Settings;
import com.appwatchdoctor.repo.Db;
import com.appwatchdoctor.service.GoalService;
import com.appwatchdoctor.service.IngestService;
import com.appwatchdoctor.service.LlmClient;
import com.appwatchdoctor.service.PushService;
import com.appwatchdoctor.service.ReportService;
import com.appwatchdoctor.service.RuleEngine;
import com.appwatchdoctor.service.SummaryBuilder;
import com.appwatchdoctor.service.TestDataService;
import com.appwatchdoctor.service.XmlImportService;
import com.fasterxml.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api")
public class ApiController {

    private final Db db;
    private final GoalService goalService;
    private final ReportService reportService;
    private final SummaryBuilder summaryBuilder;
    private final LlmClient llm;
    private final PushService pushService;
    private final TestDataService testDataService;
    private final XmlImportService xmlImportService;
    private final RuleEngine ruleEngine;
    private final ObjectMapper mapper;
    private final com.appwatchdoctor.service.WaistPlanService waistPlanService;

    public ApiController(Db db, GoalService goalService, ReportService reportService, SummaryBuilder summaryBuilder,
                         LlmClient llm, PushService pushService, TestDataService testDataService,
                         XmlImportService xmlImportService, RuleEngine ruleEngine, ObjectMapper mapper,
                         com.appwatchdoctor.service.WaistPlanService waistPlanService) {
        this.db = db;
        this.goalService = goalService;
        this.reportService = reportService;
        this.summaryBuilder = summaryBuilder;
        this.llm = llm;
        this.pushService = pushService;
        this.testDataService = testDataService;
        this.xmlImportService = xmlImportService;
        this.ruleEngine = ruleEngine;
        this.mapper = mapper;
        this.waistPlanService = waistPlanService;
    }

    // ============================================================ dashboard

    private static final String[] CARD_METRICS = {
            "resting_heart_rate", "hrv_sdnn", "oxygen_saturation", "respiratory_rate",
            "sleep_asleep_min", "step_count", "weight_kg", "vo2_max"
    };

    @GetMapping("/dashboard")
    public Map<String, Object> dashboard(@AuthenticationPrincipal Long userId, @RequestParam(required = false) String date) {
        LocalDate ref = parseDate(date, LocalDate.now());
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> profile = Json.row(db.getProfile(userId));
        out.put("profile", profile);
        out.put("serverDate", LocalDate.now().toString());
        out.put("serverTime", LocalDateTime.now().withNano(0).toString());

        List<Map<String, Object>> cards = new ArrayList<>();
        Map<String, String> findingByMetric = new LinkedHashMap<>();
        for (Map<String, Object> f : Json.rows(db.findingsRange(userId, ref, ref))) {
            String m = String.valueOf(f.get("metric"));
            String sev = String.valueOf(f.get("severity"));
            if (!findingByMetric.containsKey(m) || "red".equals(sev) || "orange".equals(sev)) findingByMetric.put(m, sev);
        }
        for (String metric : CARD_METRICS) {
            Map<String, Object> card = metricCard(userId, metric, ref);
            String fs = findingByMetric.get(metric);
            if (fs != null) card.put("status", "red".equals(fs) || "orange".equals(fs) ? "warn" : "watch");
            cards.add(card);
        }
        out.put("cards", cards);

        out.put("sleep", Json.rows(db.sleepRange(userId, ref.minusDays(6), ref)));
        out.put("findings", Json.rows(db.findingsRange(userId, ref.minusDays(14), ref)));
        out.put("reports", Json.rows(db.reports(userId, null, 8, false)));
        out.put("goals", goalService.listWithFeasibility(userId));
        out.put("alerts", Json.rows(db.alerts(userId, 5)));
        out.put("ingestLogs", Json.rows(db.ingestLogs(userId, 5)));
        out.put("recentWorkouts", Json.rows(db.workoutsRange(userId, ref.minusDays(7), ref)));
        out.put("ecg", Json.rows(db.ecgList(userId, 5)));
        out.put("newestSample", db.newestSampleTime(userId).map(LocalDateTime::toString).orElse(null));
        out.put("sampleCount", db.countSamples(userId));
        return out;
    }

    private Map<String, Object> metricCard(long userId, String metric, LocalDate ref) {
        Map<String, Object> c = new LinkedHashMap<>();
        MetricCatalog.MetricDef def = MetricCatalog.get(metric);
        String name = def != null ? def.name() : switch (metric) {
            case "sleep_asleep_min" -> "睡眠时长";
            case "sleep_deep_min" -> "深睡";
            case "sleep_rem_min" -> "快速眼动";
            case "sleep_efficiency" -> "睡眠效率";
            default -> metric;
        };
        String unit = def != null ? def.unit() : switch (metric) {
            case "sleep_asleep_min", "sleep_deep_min", "sleep_rem_min" -> "分钟";
            case "sleep_efficiency" -> "%";
            default -> "";
        };
        int precision = def != null ? def.precision() : 0;
        String better = def != null ? def.better() : "neutral";

        List<Map<String, Object>> series = seriesFor(userId, metric, ref.minusDays(29), ref);
        Map<String, Object> latestPoint = series.isEmpty() ? null : series.get(series.size() - 1);
        Double value = latestPoint == null ? null : dbl(latestPoint.get("avg"));
        String date = latestPoint == null ? null : String.valueOf(latestPoint.get("date"));

        // baseline = median of points older than the last 6 days (i.e. the previous 23 days)
        List<Double> baseVals = new ArrayList<>();
        for (Map<String, Object> p : series) {
            String d = String.valueOf(p.get("date"));
            if (d.compareTo(ref.minusDays(6).toString()) < 0) baseVals.add(dbl(p.get("avg")));
        }
        if (baseVals.size() < 4) {
            baseVals.clear();
            for (int i = 0; i < series.size() - 1; i++) baseVals.add(dbl(series.get(i).get("avg")));
        }
        Double baseline = baseVals.isEmpty() ? null : RuleEngine.median(baseVals);
        Double deltaPct = (baseline != null && baseline != 0 && value != null) ? round1((value - baseline) / baseline * 100) : null;

        String status = "ok";
        boolean vital = metric.equals("resting_heart_rate") || metric.equals("hrv_sdnn")
                || metric.equals("oxygen_saturation") || metric.equals("respiratory_rate");
        if (deltaPct != null && vital) {
            if ("lower".equals(better) && deltaPct >= 15) status = "watch";
            if ("higher".equals(better) && deltaPct <= -15) status = "watch";
        }

        List<Map<String, Object>> spark = new ArrayList<>();
        int from = Math.max(0, series.size() - 14);
        for (int i = from; i < series.size(); i++) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("date", series.get(i).get("date"));
            p.put("value", series.get(i).get("avg"));
            spark.add(p);
        }

        c.put("metric", metric);
        c.put("name", name);
        c.put("unit", unit);
        c.put("precision", precision);
        c.put("better", better);
        c.put("value", value);
        c.put("date", date);
        c.put("baseline", baseline == null ? null : round(baseline, precision + 1));
        c.put("deltaPct", deltaPct);
        c.put("status", status);
        c.put("spark", spark);
        if (def != null) c.put("description", def.desc());
        return c;
    }

    // ============================================================ metrics

    @GetMapping("/metrics/catalog")
    public List<MetricCatalog.MetricDef> catalog(@AuthenticationPrincipal Long userId) {
        List<MetricCatalog.MetricDef> out = new ArrayList<>(MetricCatalog.all());
        java.util.Set<String> known = new java.util.HashSet<>();
        for (MetricCatalog.MetricDef d : out) known.add(d.code());
        for (String m : db.distinctMetrics(userId)) {
            if (known.contains(m) || m.startsWith("sleep_")) continue;
            // custom metric created through manual measurements (e.g. 腹肌个数)
            out.add(new MetricCatalog.MetricDef(m, m, "", "自定义", 1, "neutral", "自定义指标（手动记录 / 自定义目标）"));
            known.add(m);
        }
        return out;
    }

    @GetMapping("/metrics/series")
    public Map<String, Object> series(@AuthenticationPrincipal Long userId,
                                      @RequestParam String metric,
                                      @RequestParam(required = false) String from,
                                      @RequestParam(required = false) String to) {
        LocalDate toD = parseDate(to, LocalDate.now());
        LocalDate fromD = parseDate(from, toD.minusDays(29));
        List<Map<String, Object>> points = seriesFor(userId, metric, fromD, toD);

        List<Double> vals = new ArrayList<>();
        for (Map<String, Object> p : points) vals.add(dbl(p.get("avg")));
        Double median = vals.isEmpty() ? null : RuleEngine.median(vals);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("metric", metric);
        out.put("from", fromD.toString());
        out.put("to", toD.toString());
        out.put("points", points);
        out.put("median", median);
        out.put("count", points.size());
        MetricCatalog.MetricDef def = MetricCatalog.get(metric);
        out.put("meta", def);
        return out;
    }

    @GetMapping("/metrics/raw")
    public List<Map<String, Object>> raw(@AuthenticationPrincipal Long userId,
                                         @RequestParam(required = false) String metric,
                                         @RequestParam(required = false) String from,
                                         @RequestParam(required = false) String to,
                                         @RequestParam(defaultValue = "200") int limit) {
        LocalDate toD = parseDate(to, LocalDate.now());
        LocalDate fromD = parseDate(from, toD.minusDays(30));
        int lim = Math.max(1, Math.min(2000, limit));
        return Json.rows(db.rawRange(userId, metric, fromD.atStartOfDay(), toD.plusDays(1).atStartOfDay(), lim));
    }

    @GetMapping("/sleep")
    public List<Map<String, Object>> sleep(@AuthenticationPrincipal Long userId,
                                           @RequestParam(required = false) String from,
                                           @RequestParam(required = false) String to) {
        LocalDate toD = parseDate(to, LocalDate.now());
        LocalDate fromD = parseDate(from, toD.minusDays(60));
        return Json.rows(db.sleepRange(userId, fromD, toD));
    }

    @GetMapping("/workouts")
    public List<Map<String, Object>> workouts(@AuthenticationPrincipal Long userId,
                                              @RequestParam(required = false) String from,
                                              @RequestParam(required = false) String to) {
        LocalDate toD = parseDate(to, LocalDate.now());
        LocalDate fromD = parseDate(from, toD.minusDays(90));
        return Json.rows(db.workoutsRange(userId, fromD, toD));
    }

    @GetMapping("/ecg")
    public List<Map<String, Object>> ecg(@AuthenticationPrincipal Long userId) {
        return Json.rows(db.ecgList(userId, 100));
    }

    @GetMapping("/findings")
    public List<Map<String, Object>> findings(@AuthenticationPrincipal Long userId,
                                              @RequestParam(required = false) String from,
                                              @RequestParam(required = false) String to) {
        LocalDate toD = parseDate(to, LocalDate.now());
        LocalDate fromD = parseDate(from, toD.minusDays(30));
        return Json.rows(db.findingsRange(userId, fromD, toD));
    }

    // ============================================================ reports

    @GetMapping("/reports")
    public List<Map<String, Object>> reports(@AuthenticationPrincipal Long userId,
                                             @RequestParam(required = false) String kind,
                                             @RequestParam(defaultValue = "30") int limit) {
        return Json.rows(db.reports(userId, kind, Math.min(200, Math.max(1, limit)), false));
    }

    @GetMapping("/reports/{id}")
    public ResponseEntity<?> report(@AuthenticationPrincipal Long userId, @PathVariable long id) {
        Map<String, Object> r = db.reportById(userId, id).map(Json::row).orElse(null);
        if (r == null) return ResponseEntity.status(404).body(Map.of("error", "not found"));
        return ResponseEntity.ok(r);
    }

    public record GenerateReportRequest(String kind, String date, Boolean push) {}

    @PostMapping("/reports/{id}/push")
    public ResponseEntity<?> pushReport(@AuthenticationPrincipal Long userId, @PathVariable long id) {
        Map<String, Object> r = db.reportById(userId, id).map(Json::row).orElse(null);
        if (r == null) return ResponseEntity.status(404).body(Map.of("error", "not found"));
        String title = String.valueOf(r.getOrDefault("title", "健康报告"));
        String status = String.valueOf(r.getOrDefault("status", "watch"));
        String headline = r.get("headline") == null ? "" : String.valueOf(r.get("headline"));
        StringBuilder body = new StringBuilder(ReportService.statusEmoji(status)).append(" ").append(headline);
        try {
            com.fasterxml.jackson.databind.JsonNode n = mapper.readTree(String.valueOf(r.get("structured_json")));
            com.fasterxml.jackson.databind.JsonNode sug = n.get("suggestions");
            if (sug != null && sug.isArray()) {
                if (sug.size() > 0) body.append("\n今日建议：").append(sug.get(0).asText());
                if (sug.size() > 1) body.append("\n").append(sug.get(1).asText());
            }
            com.fasterxml.jackson.databind.JsonNode qa = n.get("qa_knowledge");
            if (qa != null && qa.isArray() && !qa.isEmpty()) {
                com.fasterxml.jackson.databind.JsonNode first = qa.get(0);
                String tk = first.isObject() ? (first.has("takeaway") ? first.get("takeaway").asText() : first.path("answer").asText()) : first.asText();
                if (tk != null && !tk.isBlank()) {
                    String cut = tk.length() > 90 ? tk.substring(0, 90) + "…" : tk;
                    body.append("\n问医生回顾（").append(qa.size()).append(" 条）：").append(cut);
                }
            }
        } catch (Exception ignore) {
        }
        body.append("\n点击查看完整解读 →");
        boolean ok = pushService.pushForce(userId, String.valueOf(r.getOrDefault("kind", "daily")), title, body.toString(), null);
        if (!ok) return ResponseEntity.status(400).body(Map.of("error", "推送失败：Bark 未配置/未开启，或发送失败（详见 概览 → 最近推送）"));
        return ResponseEntity.ok(Map.of("ok", true, "message", "已推送到 iPhone（Bark）"));
    }

    @PostMapping("/reports/generate")
    public ResponseEntity<?> generateReport(@AuthenticationPrincipal Long userId, @RequestBody GenerateReportRequest req) {
        String kind = req.kind() == null ? "daily" : req.kind();
        LocalDate ref = parseDate(req.date(), LocalDate.now());
        LocalDate start, end;
        switch (kind) {
            case "weekly" -> { end = req.date() != null ? ref : LocalDate.now(); start = end.minusDays(6); }
            case "monthly" -> { end = ref; start = end.minusDays(29); }
            default -> { kind = "daily"; start = ref; end = ref; }
        }
        try {
            Map<String, Object> r = reportService.generate(userId, kind, start, end, false);
            boolean pushed = false;
            if (req.push() != null && req.push()) {
                Map<String, Object> view = Json.row(r);
                pushed = reportService.pushReport(userId, kind, start, view);
            }
            Map<String, Object> view = Json.row(db.reportByKey(userId, kind, start).orElse(r));
            view.put("pushedNow", pushed);
            return ResponseEntity.ok(view);
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    // ============================================================ goals

    @GetMapping("/goals")
    public List<Map<String, Object>> goals(@AuthenticationPrincipal Long userId) {
        return goalService.listWithFeasibility(userId);
    }

    @GetMapping("/goals/{id}")
    public ResponseEntity<?> goal(@AuthenticationPrincipal Long userId, @PathVariable long id) {
        Map<String, Object> v = goalService.view(userId, id, true);
        if (v == null) return ResponseEntity.status(404).body(Map.of("error", "not found"));
        return ResponseEntity.ok(v);
    }

    public record GoalRequest(String metric, Double startValue, Double targetValue, String startDate, String targetDate, String note, String status) {}

    @PostMapping("/goals")
    public ResponseEntity<?> createGoal(@AuthenticationPrincipal Long userId, @RequestBody GoalRequest req) {
        if (req.metric() == null || req.metric().isBlank() || req.targetValue() == null || req.targetDate() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "请填写指标、目标值与目标日期"));
        }
        String goalMetric = MetricCatalog.haeNameToCode(req.metric().trim());
        if (goalMetric.length() > 64) {
            return ResponseEntity.badRequest().body(Map.of("error", "指标名称过长（最多 64 个字符）"));
        }
        LocalDate startDate = parseDate(req.startDate(), LocalDate.now());
        LocalDate targetDate = parseDate(req.targetDate(), null);
        if (targetDate == null) return ResponseEntity.badRequest().body(Map.of("error", "目标日期格式不正确"));
        if (!targetDate.isAfter(startDate)) return ResponseEntity.badRequest().body(Map.of("error", "目标日期必须晚于开始日期"));
        Double startValue = req.startValue();
        if (startValue == null) {
            Map<String, Object> latest = db.latestSample(userId, goalMetric).map(Json::row).orElse(null);
            if (latest != null) startValue = dbl(latest.get("val"));
        }
        long id = db.insertGoal(userId, goalMetric, startValue, req.targetValue(), startDate, targetDate, req.note());
        return ResponseEntity.ok(goalService.view(userId, id, true));
    }

    @PutMapping("/goals/{id}")
    public ResponseEntity<?> updateGoal(@AuthenticationPrincipal Long userId, @PathVariable long id, @RequestBody GoalRequest req) {
        Map<String, Object> cur = db.goal(userId, id).map(Json::row).orElse(null);
        if (cur == null) return ResponseEntity.status(404).body(Map.of("error", "not found"));
        String metric = req.metric() != null && !req.metric().isBlank() ? MetricCatalog.haeNameToCode(req.metric().trim()) : String.valueOf(cur.get("metric"));
        Double startValue = req.startValue() != null ? req.startValue() : dbl(cur.get("start_value"));
        double targetValue = req.targetValue() != null ? req.targetValue() : nz(dbl(cur.get("target_value")));
        LocalDate startDate = parseDate(req.startDate(), RuleEngine.toLocalDate(cur.get("start_date")));
        LocalDate targetDate = parseDate(req.targetDate(), RuleEngine.toLocalDate(cur.get("target_date")));
        String note = req.note() != null ? req.note() : (cur.get("note") == null ? null : String.valueOf(cur.get("note")));
        String status = req.status() != null ? req.status() : String.valueOf(cur.get("status"));
        db.updateGoal(userId, id, metric, startValue, targetValue, startDate, targetDate, note, status);
        return ResponseEntity.ok(goalService.view(userId, id, true));
    }

    @DeleteMapping("/goals/{id}")
    public Map<String, Object> deleteGoal(@AuthenticationPrincipal Long userId, @PathVariable long id) {
        db.deleteGoal(userId, id);
        return Map.of("ok", true);
    }

    // ============================================================ manual measurements

    public record MeasurementRequest(String metric, Double value, String ts, String note) {}

    @PostMapping("/measurements")
    public ResponseEntity<?> addMeasurement(@AuthenticationPrincipal Long userId, @RequestBody MeasurementRequest req) {
        if (req.metric() == null || req.metric().isBlank() || req.value() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "请填写指标和数值"));
        }
        String metricName = req.metric().trim();
        if (metricName.length() > 64) {
            return ResponseEntity.badRequest().body(Map.of("error", "指标名称过长（最多 64 个字符）"));
        }
        LocalDateTime ts = IngestService.parseDateTime(req.ts());
        if (ts == null) ts = LocalDateTime.now().withSecond(0).withNano(0);
        double v = req.value();
        String metric = MetricCatalog.haeNameToCode(metricName);
        if (("body_fat_pct".equals(metric) || "oxygen_saturation".equals(metric)) && v > 0 && v <= 1.5) v = v * 100;
        MetricCatalog.MetricDef def = MetricCatalog.get(metric);
        db.upsertSample(userId, metric, ts, v, null, null, def != null ? def.unit() : "", "manual", false);
        try {
            ruleEngine.evaluate(userId, ts.toLocalDate(), false, false);
        } catch (Exception ignore) {
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("metric", metric);
        out.put("value", v);
        out.put("ts", ts.toString());
        return ResponseEntity.ok(out);
    }

    @GetMapping("/measurements")
    public List<Map<String, Object>> measurements(@AuthenticationPrincipal Long userId,
                                                  @RequestParam(required = false) String metric,
                                                  @RequestParam(defaultValue = "100") int limit) {
        LocalDateTime from = LocalDateTime.now().minusYears(3);
        LocalDateTime to = LocalDateTime.now().plusDays(1);
        List<Map<String, Object>> rows = Json.rows(db.rawRange(userId, metric, from, to, Math.min(500, Math.max(1, limit))));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            if ("manual".equals(String.valueOf(r.get("source"))) || metric != null) out.add(r);
        }
        return out;
    }

    @DeleteMapping("/measurements/{id}")
    public Map<String, Object> deleteMeasurement(@AuthenticationPrincipal Long userId, @PathVariable long id) {
        int n = db.deleteSample(userId, id);
        return Map.of("ok", n > 0);
    }

    // ============================================================ settings

    @GetMapping("/settings")
    public Map<String, Object> getSettings(@AuthenticationPrincipal Long userId) {
        Settings s = db.loadSettings(userId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("timezone", s.timezone);
        out.put("includeTestData", s.includeTestData);
        out.put("ingestKey", s.ingestKey);
        Map<String, Object> push = new LinkedHashMap<>();
        push.put("enabled", s.push.enabled);
        push.put("barkBaseUrl", s.push.barkBaseUrl);
        push.put("group", s.push.group);
        push.put("sound", s.push.sound);
        push.put("level", s.push.level);
        push.put("icon", s.push.icon);
        push.put("clickUrl", s.push.clickUrl);
        out.put("push", push);
        Map<String, Object> sch = new LinkedHashMap<>();
        sch.put("dailyEnabled", s.schedule.dailyEnabled);
        sch.put("dailyTime", s.schedule.dailyTime);
        sch.put("weeklyEnabled", s.schedule.weeklyEnabled);
        sch.put("weeklyDay", s.schedule.weeklyDay);
        sch.put("weeklyTime", s.schedule.weeklyTime);
        sch.put("monthlyEnabled", s.schedule.monthlyEnabled);
        sch.put("monthlyDay", s.schedule.monthlyDay);
        sch.put("monthlyTime", s.schedule.monthlyTime);
        sch.put("anomalyEnabled", s.schedule.anomalyEnabled);
        sch.put("planMorningEnabled", s.schedule.planMorningEnabled);
        sch.put("planMorningTime", s.schedule.planMorningTime);
        sch.put("planWorkoutEnabled", s.schedule.planWorkoutEnabled);
        sch.put("planWorkoutTime", s.schedule.planWorkoutTime);
        out.put("schedule", sch);
        out.put("planStartDate", s.planStartDate);
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("enabled", s.llm.enabled);
        l.put("baseUrl", s.llm.baseUrl);
        l.put("model", s.llm.model);
        l.put("temperature", s.llm.temperature);
        l.put("maxTokens", s.llm.maxTokens);
        l.put("systemPromptExtra", s.llm.systemPromptExtra);
        l.put("hasApiKey", s.llm.apiKey != null && !s.llm.apiKey.isBlank());
        l.put("apiKey", "");
        out.put("llm", l);

        Map<String, Object> p = Json.row(db.getProfile(userId));
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("displayName", p.get("display_name"));
        profile.put("gender", p.get("gender"));
        profile.put("birthDate", p.get("birth_date"));
        profile.put("heightCm", p.get("height_cm"));
        out.put("profile", profile);
        return out;
    }

    @SuppressWarnings("unchecked")
    @PutMapping("/settings")
    public ResponseEntity<?> putSettings(@AuthenticationPrincipal Long userId, @RequestBody Map<String, Object> body) {
        Settings s = db.loadSettings(userId);
        try {
            if (body.get("timezone") instanceof String tz && !tz.isBlank()) s.timezone = tz;
            if (body.get("includeTestData") instanceof Boolean b) s.includeTestData = b;

            if (body.get("push") instanceof Map<?, ?> p) {
                Map<String, Object> m = (Map<String, Object>) p;
                if (m.get("enabled") instanceof Boolean b) s.push.enabled = b;
                if (m.get("barkBaseUrl") instanceof String v) s.push.barkBaseUrl = v.trim();
                if (m.get("group") instanceof String v) s.push.group = v.trim();
                if (m.get("sound") instanceof String v) s.push.sound = v.trim();
                if (m.get("level") instanceof String v) s.push.level = v.trim();
                if (m.get("icon") instanceof String v) s.push.icon = v.trim();
                if (m.get("clickUrl") instanceof String v) s.push.clickUrl = v.trim();
            }
            if (body.get("schedule") instanceof Map<?, ?> p) {
                Map<String, Object> m = (Map<String, Object>) p;
                if (m.get("dailyEnabled") instanceof Boolean b) s.schedule.dailyEnabled = b;
                if (m.get("dailyTime") instanceof String v) s.schedule.dailyTime = v;
                if (m.get("weeklyEnabled") instanceof Boolean b) s.schedule.weeklyEnabled = b;
                if (m.get("weeklyDay") instanceof Number n) s.schedule.weeklyDay = n.intValue();
                if (m.get("weeklyTime") instanceof String v) s.schedule.weeklyTime = v;
                if (m.get("monthlyEnabled") instanceof Boolean b) s.schedule.monthlyEnabled = b;
                if (m.get("monthlyDay") instanceof Number n) s.schedule.monthlyDay = n.intValue();
                if (m.get("monthlyTime") instanceof String v) s.schedule.monthlyTime = v;
                if (m.get("anomalyEnabled") instanceof Boolean b) s.schedule.anomalyEnabled = b;
                if (m.get("planMorningEnabled") instanceof Boolean b) s.schedule.planMorningEnabled = b;
                if (m.get("planMorningTime") instanceof String v) s.schedule.planMorningTime = v;
                if (m.get("planWorkoutEnabled") instanceof Boolean b) s.schedule.planWorkoutEnabled = b;
                if (m.get("planWorkoutTime") instanceof String v) s.schedule.planWorkoutTime = v;
            }
            if (body.get("llm") instanceof Map<?, ?> p) {
                Map<String, Object> m = (Map<String, Object>) p;
                if (m.get("enabled") instanceof Boolean b) s.llm.enabled = b;
                if (m.get("baseUrl") instanceof String v && !v.isBlank()) s.llm.baseUrl = v.trim();
                if (m.get("model") instanceof String v && !v.isBlank()) s.llm.model = v.trim();
                if (m.get("temperature") instanceof Number n) s.llm.temperature = n.doubleValue();
                if (m.get("maxTokens") instanceof Number n) s.llm.maxTokens = n.intValue();
                if (m.get("systemPromptExtra") instanceof String v) s.llm.systemPromptExtra = v;
                if (Boolean.TRUE.equals(m.get("clearApiKey"))) s.llm.apiKey = "";
                else if (m.get("apiKey") instanceof String v && !v.isBlank()) s.llm.apiKey = v.trim();
            }
            if (body.get("profile") instanceof Map<?, ?> p) {
                Map<String, Object> m = (Map<String, Object>) p;
                Map<String, Object> cur = Json.row(db.getProfile(userId));
                String displayName = m.get("displayName") instanceof String v ? v : str(cur.get("display_name"));
                String gender = m.get("gender") instanceof String v ? v : str(cur.get("gender"));
                LocalDate birth = m.get("birthDate") instanceof String v && !v.isBlank() ? parseDate(v, null) : RuleEngine.toLocalDate(cur.get("birth_date"));
                Double height = m.get("heightCm") instanceof Number n ? n.doubleValue() : dbl(cur.get("height_cm"));
                db.upsertProfile(userId, displayName, gender, birth, height);
            }
            db.saveSettings(userId, s);
            return ResponseEntity.ok(getSettings(userId));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    @GetMapping("/plan/link")
    public Map<String, Object> planLink(@AuthenticationPrincipal Long userId) {
        LocalDate today = LocalDate.now();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", today.toString());
        out.put("token", waistPlanService.tokenFor(userId, today));
        out.put("url", waistPlanService.planUrl(userId, today));
        return out;
    }

    @PostMapping("/plan/push")
    public Map<String, Object> planPush(@AuthenticationPrincipal Long userId, @RequestBody(required = false) Map<String, String> body) {
        String kind = body == null ? "morning" : String.valueOf(body.getOrDefault("kind", "morning"));
        LocalDate today = LocalDate.now();
        boolean ok = "workout".equalsIgnoreCase(kind)
                ? waistPlanService.workoutPush(userId, today, true)
                : waistPlanService.morningPush(userId, today, true);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", ok);
        out.put("message", ok ? "已推送到 iPhone（Bark），点通知即可打开今日计划" : "推送失败：请检查 Bark 是否启用（配置 → iPhone 推送）");
        return out;
    }

    @PostMapping("/push/test")
    public Map<String, Object> testPush(@AuthenticationPrincipal Long userId) {
        String r = pushService.test(userId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", "ok".equals(r));
        out.put("message", "ok".equals(r) ? "测试推送已发送，请查看 iPhone 上的 Bark 通知" : r);
        return out;
    }

    @PostMapping("/settings/rotate-ingest-key")
    public Map<String, Object> rotateKey(@AuthenticationPrincipal Long userId) {
        Settings s = db.loadSettings(userId);
        s.ingestKey = DataInitializer.randomKey();
        db.saveSettings(userId, s);
        return Map.of("ok", true, "ingestKey", s.ingestKey);
    }

    // ============================================================ usage / alerts / logs

    @GetMapping("/usage")
    public Map<String, Object> usage(@AuthenticationPrincipal Long userId, @RequestParam(defaultValue = "30") int days) {
        int d = Math.min(365, Math.max(1, days));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totals", Json.row(db.usageTotals(userId)));
        out.put("byDay", Json.rows(db.usageDaily(userId, d)));
        out.put("byPurpose", Json.rows(db.usageByPurpose(userId)));
        out.put("byModel", Json.rows(db.usageByModel(userId)));
        out.put("llmConfigured", llm.isConfigured(db.loadSettings(userId)));
        return out;
    }

    @GetMapping("/alerts")
    public List<Map<String, Object>> alerts(@AuthenticationPrincipal Long userId, @RequestParam(defaultValue = "30") int limit) {
        return Json.rows(db.alerts(userId, Math.min(200, Math.max(1, limit))));
    }

    @GetMapping("/ingest/logs")
    public List<Map<String, Object>> ingestLogs(@AuthenticationPrincipal Long userId, @RequestParam(defaultValue = "30") int limit) {
        return Json.rows(db.ingestLogs(userId, Math.min(200, Math.max(1, limit))));
    }

    // ============================================================ admin: demo data / xml import

    @PostMapping("/admin/seed-test-data")
    public Map<String, Object> seedTestData(@AuthenticationPrincipal Long userId, @RequestParam(defaultValue = "90") int days) {
        return testDataService.seed(userId, days);
    }

    @DeleteMapping("/admin/test-data")
    public Map<String, Object> purgeTestData(@AuthenticationPrincipal Long userId) {
        return testDataService.purge(userId);
    }

    @org.springframework.beans.factory.annotation.Value("${watchdoctor.import-dir:/opt/appwatchdoctor/import}")
    private String importDir;

    /** Server-side import of a large export.xml already uploaded to the import directory (admin only). */
    @PostMapping("/admin/import-xml-path")
    public ResponseEntity<?> importXmlPath(@AuthenticationPrincipal Long userId, @RequestBody Map<String, String> body) {
        String raw = body.getOrDefault("path", "").trim();
        if (raw.isEmpty()) return ResponseEntity.badRequest().body(Map.of("error", "缺少 path"));
        java.nio.file.Path p = java.nio.file.Path.of(raw).toAbsolutePath().normalize();
        java.nio.file.Path allowed = java.nio.file.Path.of(importDir).toAbsolutePath().normalize();
        if (!p.startsWith(allowed)) return ResponseEntity.badRequest().body(Map.of("error", "只允许导入 " + allowed + " 目录下的文件"));
        if (!java.nio.file.Files.isRegularFile(p)) return ResponseEntity.status(404).body(Map.of("error", "文件不存在: " + p));
        boolean replace = "true".equalsIgnoreCase(String.valueOf(body.getOrDefault("replace", "false")));
        try (java.io.InputStream fin = java.nio.file.Files.newInputStream(p);
             java.io.InputStream in = p.getFileName().toString().endsWith(".gz")
                     ? new java.util.zip.GZIPInputStream(new java.io.BufferedInputStream(fin, 1 << 16))
                     : new java.io.BufferedInputStream(fin, 1 << 16)) {
            return ResponseEntity.ok(xmlImportService.importXml(userId, in, replace));
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("error", "解析失败: " + e.getMessage()));
        }
    }

    /** Removes all samples of one metric (e.g. to clean up a mis-named custom metric). */
    @DeleteMapping("/admin/metrics/{metric}")
    public Map<String, Object> deleteMetric(@AuthenticationPrincipal Long userId, @PathVariable String metric) {
        int n = db.deleteSamplesByMetric(userId, metric);
        return Map.of("ok", true, "deleted", n);
    }

    @PostMapping("/admin/import-xml")
    public ResponseEntity<?> importXml(@AuthenticationPrincipal Long userId, @RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) return ResponseEntity.badRequest().body(Map.of("error", "请选择 export.xml 文件"));
        try (var in = file.getInputStream()) {
            return ResponseEntity.ok(xmlImportService.importXml(userId, in));
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("error", "解析失败: " + e.getMessage()));
        }
    }

    // ============================================================ ask (free-form Q&A grounded on the data pack)

    public record AskRequest(String question) {}

    @PostMapping("/ask")
    public ResponseEntity<?> ask(@AuthenticationPrincipal Long userId, @RequestBody AskRequest req) {
        if (req.question() == null || req.question().isBlank()) return ResponseEntity.badRequest().body(Map.of("error", "请输入问题"));
        Settings s = db.loadSettings(userId);
        if (!llm.isConfigured(s)) {
            return ResponseEntity.status(400).body(Map.of("error", "尚未配置大模型 API Key，请到「配置」页面填写后再使用问答"));
        }
        LocalDate today = LocalDate.now();
        Map<String, Object> summary = summaryBuilder.build(userId, "weekly", today.minusDays(6), today);
        String data;
        try {
            data = mapper.writeValueAsString(summary);
        } catch (Exception e) {
            data = "{}";
        }
        String system = "你是一位严谨的健康数据分析助手，基于用户 Apple Watch 的健康数据回答问题。规则：只依据提供的数据作答，没有数据的指标不要编造；不做疾病诊断，不开药、不给剂量；给出可执行建议；发现危险信号时建议尽快就医；回答使用中文，控制在 250 字以内，条理清晰。";
        String user = "我的健康数据包（JSON）：\n" + data + "\n\n我的问题：" + req.question();
        LlmClient.LlmResult r = llm.chat(userId, "ask", system, user, false);
        if (!r.ok()) {
            return ResponseEntity.status(502).body(Map.of("error", "模型调用失败：" + (r.notConfigured() ? "未配置" : r.error())));
        }
        // persist every Q&A so weekly reports can summarise the knowledge the user asked about
        db.insertAsk(userId, req.question().trim(), r.content(), r.model(), r.promptTokens() + r.completionTokens());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("answer", r.content());
        out.put("model", r.model());
        out.put("tokens", r.promptTokens() + r.completionTokens());
        return ResponseEntity.ok(out);
    }

    @GetMapping("/ask/history")
    public List<Map<String, Object>> askHistory(@AuthenticationPrincipal Long userId, @RequestParam(defaultValue = "50") int limit) {
        return Json.rows(db.askHistory(userId, Math.min(200, Math.max(1, limit))));
    }

    @DeleteMapping("/ask/history/{id}")
    public Map<String, Object> deleteAsk(@AuthenticationPrincipal Long userId, @PathVariable long id) {
        db.deleteAsk(userId, id);
        return Map.of("ok", true);
    }

    // ============================================================ helpers

    /** Daily series in a unified shape: [{date, avg, min, max, count}], including pseudo sleep metrics. */
    private List<Map<String, Object>> seriesFor(long userId, String metric, LocalDate from, LocalDate to) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (metric != null && metric.startsWith("sleep_")) {
            for (Map<String, Object> r : Json.rows(db.sleepRange(userId, from, to))) {
                Double asleep = dbl(r.get("asleep_min")), inBed = dbl(r.get("in_bed_min"));
                Double deep = dbl(r.get("deep_min")), rem = dbl(r.get("rem_min"));
                Double v = switch (metric) {
                    case "sleep_asleep_min" -> asleep;
                    case "sleep_deep_min" -> deep;
                    case "sleep_rem_min" -> rem;
                    case "sleep_efficiency" -> (asleep != null && inBed != null && inBed > 0) ? asleep / inBed * 100 : null;
                    default -> null;
                };
                if (v == null) continue;
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("date", r.get("night_date"));
                p.put("avg", v);
                p.put("min", v);
                p.put("max", v);
                p.put("count", 1);
                out.add(p);
            }
            return out;
        }
        for (Map<String, Object> r : Json.rows(db.dailySeries(userId, metric, from, to))) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("date", r.get("d"));
            p.put("avg", dbl(r.get("avg")));
            p.put("min", dbl(r.get("min")));
            p.put("max", dbl(r.get("max")));
            p.put("count", r.get("cnt") == null ? 0 : ((Number) r.get("cnt")).longValue());
            out.add(p);
        }
        return out;
    }

    private static LocalDate parseDate(String s, LocalDate def) {
        if (s == null || s.isBlank()) return def;
        try {
            return LocalDate.parse(s.trim().substring(0, 10));
        } catch (Exception e) {
            return def;
        }
    }

    private static Double dbl(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        if (o instanceof String s) {
            try { return Double.parseDouble(s); } catch (Exception ignore) {}
        }
        return null;
    }

    private static double nz(Double d) { return d == null ? 0 : d; }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static double round(double v, int precision) {
        double f = Math.pow(10, precision);
        return Math.round(v * f) / f;
    }

    private static double round1(double v) { return Math.round(v * 10.0) / 10.0; }
}
