package com.appwatchdoctor.service;

import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.appwatchdoctor.domain.MetricCatalog;
import com.appwatchdoctor.repo.Db;

/**
 * Turns raw tables into a compact JSON "data pack" (a few hundred tokens) that is fed to the LLM.
 * The model never sees raw sample streams.
 */
@Service
public class SummaryBuilder {

    private static final String[] SUMMARY_METRICS = new String[]{
            "resting_heart_rate", "hrv_sdnn", "oxygen_saturation", "respiratory_rate", "heart_rate",
            "vo2_max", "step_count", "active_energy", "exercise_minutes", "weight_kg", "body_fat_pct"
    };

    private final Db db;
    private final GoalService goalService;
    private final WaistPlanService waistPlanService;

    public SummaryBuilder(Db db, GoalService goalService, WaistPlanService waistPlanService) {
        this.db = db;
        this.goalService = goalService;
        this.waistPlanService = waistPlanService;
    }

    public Map<String, Object> build(long userId, String kind, LocalDate periodStart, LocalDate periodEnd) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("report_type", kind);
        out.put("period", Map.of("start", periodStart.toString(), "end", periodEnd.toString()));
        out.put("generated_for_date", periodEnd.toString());
        out.put("profile", profile(userId));

        // ---- scalar metrics
        Map<String, Object> metrics = new LinkedHashMap<>();
        LocalDate baseFrom = periodStart.minusDays(28);
        for (String metric : SUMMARY_METRICS) {
            MetricCatalog.MetricDef def = MetricCatalog.get(metric);
            List<Map<String, Object>> rows = db.dailySeries(userId, metric, baseFrom, periodEnd);
            if (rows.isEmpty()) continue;
            List<double[]> period = new ArrayList<>(); // [dayIndex, avg]
            List<Double> baseline = new ArrayList<>();
            List<Double> periodVals = new ArrayList<>();
            double pMin = Double.MAX_VALUE, pMax = -Double.MAX_VALUE;
            for (Map<String, Object> r : rows) {
                LocalDate d = RuleEngine.toLocalDate(col(r, "d"));
                if (d == null) continue;
                Double avg = dbl(col(r, "avg"));
                if (avg == null) continue;
                Double mn = dbl(col(r, "min"));
                Double mx = dbl(col(r, "max"));
                if (d.isBefore(periodStart)) {
                    baseline.add(avg);
                } else {
                    period.add(new double[]{d.toEpochDay(), avg});
                    periodVals.add(avg);
                    if (mn != null) pMin = Math.min(pMin, mn);
                    if (mx != null) pMax = Math.max(pMax, mx);
                }
            }
            if (periodVals.isEmpty() && baseline.isEmpty()) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", def != null ? def.name() : metric);
            m.put("unit", def != null ? def.unit() : "");
            if (!periodVals.isEmpty()) {
                m.put("latest", r1(periodVals.get(periodVals.size() - 1)));
                m.put("period_median", r1(RuleEngine.median(periodVals)));
                m.put("period_min", r1(pMin));
                m.put("period_max", r1(pMax));
                m.put("days_with_data", periodVals.size());
            }
            if (!baseline.isEmpty()) {
                double bmed = RuleEngine.median(baseline);
                m.put("baseline_28d_median", r1(bmed));
                m.put("baseline_days", baseline.size());
                if (!periodVals.isEmpty() && bmed != 0) {
                    m.put("delta_pct_vs_baseline", r1((RuleEngine.median(periodVals) - bmed) / bmed * 100));
                }
            }
            metrics.put(metric, m);
        }
        out.put("metrics", metrics);

        // ---- sleep
        List<Map<String, Object>> sleepRows = db.sleepRange(userId, periodStart.minusDays(6), periodEnd);
        Map<String, Object> sleep = new LinkedHashMap<>();
        List<Map<String, Object>> nights = new ArrayList<>();
        double sumAsleep = 0, sumEff = 0;
        int nAsleep = 0, nEff = 0;
        for (Map<String, Object> r : sleepRows) {
            LocalDate night = RuleEngine.toLocalDate(col(r, "night_date"));
            if (night == null || night.isBefore(periodStart)) continue;
            Map<String, Object> n = new LinkedHashMap<>();
            n.put("night", night.toString());
            n.put("asleep_min", r0(dbl(col(r, "asleep_min"))));
            Double asleep = dbl(col(r, "asleep_min"));
            Double inBed = dbl(col(r, "in_bed_min"));
            n.put("deep_min", r0(dbl(col(r, "deep_min"))));
            n.put("rem_min", r0(dbl(col(r, "rem_min"))));
            n.put("core_min", r0(dbl(col(r, "core_min"))));
            n.put("awake_min", r0(dbl(col(r, "awake_min"))));
            Object st = col(r, "sleep_start"), en = col(r, "sleep_end");
            if (st != null) n.put("sleep_start", String.valueOf(st).substring(Math.max(0, String.valueOf(st).length() - 8), Math.max(0, String.valueOf(st).length() - 3)));
            if (en != null) n.put("sleep_end", String.valueOf(en).substring(Math.max(0, String.valueOf(en).length() - 8), Math.max(0, String.valueOf(en).length() - 3)));
            if (asleep != null) { sumAsleep += asleep; nAsleep++; }
            if (asleep != null && inBed != null && inBed > 0) { sumEff += asleep / inBed * 100; nEff++; }
            nights.add(n);
        }
        if (!nights.isEmpty()) {
            sleep.put("nights", nights);
            if (nAsleep > 0) sleep.put("avg_asleep_min", r0(sumAsleep / nAsleep));
            if (nEff > 0) sleep.put("avg_efficiency_pct", r1(sumEff / nEff));
            out.put("sleep", sleep);
        }

        // ---- workouts
        List<Map<String, Object>> wks = db.workoutsRange(userId, periodStart, periodEnd);
        List<Map<String, Object>> wl = new ArrayList<>();
        double totalMin = 0, totalKm = 0;
        for (Map<String, Object> w : wks) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("date", String.valueOf(col(w, "start_ts")).substring(0, 10));
            x.put("name", col(w, "name"));
            Double dur = dbl(col(w, "duration_s"));
            x.put("duration_min", dur == null ? null : r0(dur / 60));
            if (dur != null) totalMin += dur / 60;
            Double km = dbl(col(w, "distance_km"));
            if (km != null) { x.put("distance_km", r1(km)); totalKm += km; }
            Double avgHr = dbl(col(w, "avg_hr"));
            if (avgHr != null) x.put("avg_hr", r0(avgHr));
            wl.add(x);
        }
        if (!wl.isEmpty()) {
            Map<String, Object> wo = new LinkedHashMap<>();
            wo.put("count", wl.size());
            wo.put("total_minutes", r0(totalMin));
            wo.put("total_distance_km", r1(totalKm));
            wo.put("items", wl);
            out.put("workouts", wo);
        }

        // ---- findings
        List<Map<String, Object>> fs = new ArrayList<>();
        for (Map<String, Object> f : db.findingsRange(userId, periodStart, periodEnd)) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("date", String.valueOf(col(f, "finding_date")));
            x.put("severity", col(f, "severity"));
            x.put("title", col(f, "title"));
            x.put("detail", col(f, "detail"));
            fs.add(x);
        }
        out.put("rule_findings", fs);

        // ---- goals
        List<Map<String, Object>> goals = new ArrayList<>();
        for (Map<String, Object> gv : goalService.listWithFeasibility(userId)) {
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("metric", gv.get("metric"));
            g.put("current", gv.get("currentValue"));
            g.put("target", gv.get("targetValue"));
            g.put("target_date", gv.get("targetDate"));
            g.put("verdict", gv.get("verdictLabel"));
            g.put("trend_per_week", gv.get("trendPerWeek"));
            g.put("note", gv.get("advice"));
            goals.add(g);
        }
        if (!goals.isEmpty()) out.put("goals", goals);

        // ---- data quality
        LocalDate cursor = periodStart;
        int days = 0, hrDays = 0, sleepNights = 0;
        java.util.Set<String> hrSet = new java.util.HashSet<>();
        for (Map<String, Object> r : db.dailySeries(userId, "heart_rate", periodStart, periodEnd)) {
            LocalDate d = RuleEngine.toLocalDate(col(r, "d"));
            if (d != null) hrSet.add(d.toString());
        }
        while (!cursor.isAfter(periodEnd)) { days++; if (hrSet.contains(cursor.toString())) hrDays++; cursor = cursor.plusDays(1); }
        for (Map<String, Object> r : sleepRows) {
            LocalDate nd = RuleEngine.toLocalDate(col(r, "night_date"));
            if (nd != null && !nd.isBefore(periodStart) && !nd.isAfter(periodEnd)) sleepNights++;
        }
        Map<String, Object> dq = new LinkedHashMap<>();
        dq.put("days_in_period", days);
        dq.put("days_with_heart_rate", hrDays);
        dq.put("nights_with_sleep", sleepNights);
        dq.put("note", hrDays == 0 ? "该周期没有心率数据，可能未佩戴手表或尚未同步" : (hrDays < days ? "部分日期数据缺失，解读时请注意" : "数据完整"));
        out.put("data_quality", dq);

        // ---- waist plan: today's check-in state + waist goal (state as of now)
        try {
            Map<String, Object> p = waistPlanService.buildPlan(userId, LocalDate.now());
            Map<String, Object> wp = new LinkedHashMap<>();
            wp.put("state_as_of", LocalDate.now().toString());
            wp.put("plan_day", p.get("dayIndex") + "/" + WaistPlanService.TOTAL_DAYS);
            wp.put("week", p.get("weekIndex"));
            wp.put("workout_today", p.get("workoutTitle"));
            Object prObj = p.get("progress");
            if (prObj instanceof Map<?, ?> pr) {
                wp.put("today_tasks_done", pr.get("done"));
                wp.put("today_tasks_total", pr.get("total"));
                wp.put("today_completion_pct", pr.get("pct"));
            }
            Object stObj = p.get("stats");
            if (stObj instanceof Map<?, ?> st) {
                wp.put("last7_days_checked", st.get("daysCheckedLast7"));
                wp.put("last7_tasks_checked", st.get("tasksCheckedLast7"));
            }
            Object wObj = p.get("waist");
            if (wObj instanceof Map<?, ?> waist) {
                Map<String, Object> w = new LinkedHashMap<>();
                Object gObj = waist.get("goal");
                if (gObj instanceof Map<?, ?> g) {
                    w.put("target_cm", g.get("targetValue"));
                    w.put("current_cm", g.get("currentValue"));
                    w.put("target_date", g.get("targetDate"));
                    w.put("verdict", g.get("verdictLabel"));
                    w.put("trend_cm_per_week", g.get("trendPerWeek"));
                }
                if (waist.get("latestValue") != null) w.put("latest_measured_cm", waist.get("latestValue"));
                if (waist.get("latestAt") != null) w.put("latest_measured_at", String.valueOf(waist.get("latestAt")).substring(0, 10));
                if (!w.isEmpty()) wp.put("waist", w);
            }
            out.put("waist_plan", wp);
        } catch (Exception ignore) {
        }

        // ---- questions asked via "问医生" within this period (weekly report summarises them as knowledge)
        try {
            List<Map<String, Object>> asks = db.askHistoryBetween(userId, periodStart, periodEnd);
            if (!asks.isEmpty()) {
                List<Map<String, Object>> list = new ArrayList<>();
                int cnt = 0;
                for (Map<String, Object> r : asks) {
                    if (cnt++ >= 15) break;
                    Map<String, Object> q = new LinkedHashMap<>();
                    q.put("date", String.valueOf(col(r, "created_at")).substring(0, 10));
                    q.put("question", String.valueOf(col(r, "question")));
                    String ans = String.valueOf(col(r, "answer"));
                    q.put("answer", ans.length() > 600 ? ans.substring(0, 600) + "…" : ans);
                    list.add(q);
                }
                out.put("asked_questions", list);
                out.put("asked_questions_count", asks.size());
            }
        } catch (Exception ignore) {
        }

        return out;
    }

    private Map<String, Object> profile(long userId) {
        Map<String, Object> p = new LinkedHashMap<>();
        Map<String, Object> row = db.getProfile(userId);
        LocalDate birth = RuleEngine.toLocalDate(col(row, "birth_date"));
        if (birth != null) {
            p.put("age", Period.between(birth, LocalDate.now()).getYears());
            p.put("birth_date", birth.toString());
        }
        Object gender = col(row, "gender");
        if (gender != null) p.put("sex", "male".equalsIgnoreCase(String.valueOf(gender)) ? "男" : ("female".equalsIgnoreCase(String.valueOf(gender)) ? "女" : String.valueOf(gender)));
        Double h = dbl(col(row, "height_cm"));
        if (h != null) p.put("height_cm", h);
        var w = db.latestSample(userId, "weight_kg");
        if (w.isPresent()) p.put("weight_kg", r1(dbl(col(w.get(), "val"))));
        p.put("device", "Apple Watch Series 7 (单导联 ECG、光学心率、血氧、无皮温/血压)");
        return p;
    }

    private static Object col(Map<String, Object> row, String lower) {
        for (var e : row.entrySet()) if (e.getKey().equalsIgnoreCase(lower)) return e.getValue();
        return null;
    }

    private static Double dbl(Object o) { return o instanceof Number n ? n.doubleValue() : null; }

    private static double r0(Double d) { return d == null ? 0 : Math.round(d); }
    private static double r1(Double d) { return d == null ? 0 : Math.round(d * 10.0) / 10.0; }
}
