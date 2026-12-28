package com.appwatchdoctor.service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.appwatchdoctor.repo.Db;

/** Goals (weight / body fat / ...) and a transparent, deterministic feasibility estimate. */
@Service
public class GoalService {

    private final Db db;

    public GoalService(Db db) {
        this.db = db;
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> listWithFeasibility(long userId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> g : db.goals(userId)) {
            out.add(toView(userId, g, false));
        }
        return out;
    }

    public Map<String, Object> view(long userId, long goalId, boolean withSeries) {
        Map<String, Object> g = db.goal(userId, goalId).orElse(null);
        if (g == null) return null;
        return toView(userId, g, withSeries);
    }

    /** Normalizes H2 column names (upper case) into the camelCase map the frontend expects. */
    private static Object col(Map<String, Object> row, String lower) {
        for (var e : row.entrySet()) {
            if (e.getKey().equalsIgnoreCase(lower)) return e.getValue();
        }
        return null;
    }

    private static Double dbl(Object o) {
        return o instanceof Number n ? n.doubleValue() : null;
    }

    public Map<String, Object> toView(long userId, Map<String, Object> g, boolean withSeries) {
        double target = dbl(col(g, "target_value")) == null ? 0 : dbl(col(g, "target_value"));
        Double startValue = dbl(col(g, "start_value"));
        LocalDate startDate = coerceDate(col(g, "start_date"));
        LocalDate targetDate = coerceDate(col(g, "target_date"));
        String status = String.valueOf(col(g, "status"));
        String metric = String.valueOf(col(g, "metric"));
        LocalDate today = LocalDate.now();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", ((Number) col(g, "id")).longValue());
        out.put("metric", metric);
        out.put("startValue", startValue);
        out.put("targetValue", target);
        out.put("startDate", startDate.toString());
        out.put("targetDate", targetDate.toString());
        out.put("note", col(g, "note"));
        out.put("status", status);

        // use at least the last 90 days of history (so a goal created "today" still sees past measurements),
        // and everything since startDate when the goal is older than 90 days
        LocalDate from = startDate.isBefore(today.minusDays(90)) ? startDate.minusDays(7) : today.minusDays(90);
        LocalDate to = today.isAfter(targetDate) ? today : targetDate;
        List<double[]> pts = new ArrayList<>(); // [epochDay, value]
        List<Map<String, Object>> series = new ArrayList<>();
        for (Map<String, Object> row : db.dailySeries(userId, metric, from, today.isBefore(to) ? today : to)) {
            LocalDate d = RuleEngine.toLocalDate(col(row, "d"));
            Double v = dbl(col(row, "avg"));
            if (d == null || v == null) continue;
            pts.add(new double[]{d.toEpochDay(), v});
            if (withSeries) {
                Map<String, Object> pt = new LinkedHashMap<>();
                pt.put("date", d.toString());
                pt.put("value", v);
                series.add(pt);
            }
        }
        Double current = pts.isEmpty() ? null : pts.get(pts.size() - 1)[1];
        if (current == null) current = startValue;
        if (startValue == null) startValue = pts.isEmpty() ? null : pts.get(0)[1];

        long daysLeft = ChronoUnit.DAYS.between(today, targetDate);
        out.put("currentValue", current);
        if (startValue != null) out.put("startValue", startValue);

        // progress
        Double progress = null;
        if (startValue != null && current != null && Math.abs(target - startValue) > 1e-9) {
            progress = (current - startValue) / (target - startValue);
            progress = Math.max(0, Math.min(1.0, progress));
        }
        out.put("progressPct", progress == null ? null : Math.round(progress * 1000) / 10.0);
        out.put("daysLeft", daysLeft);

        // ---- linear regression on the measurement points (days -> value)
        double[] reg = regression(pts);
        Double slopePerDay = reg == null ? null : reg[0];
        Double slopePerWeek = slopePerDay == null ? null : slopePerDay * 7;
        out.put("trendPerWeek", slopePerWeek == null ? null : round2(slopePerWeek));
        Double projected = null;
        if (current != null && slopePerDay != null) {
            projected = current + slopePerDay * Math.max(daysLeft, 0);
            out.put("projectedValue", round2(projected));
        }

        // ---- verdict
        String verdict;
        String label;
        String message;
        String advice;

        double safePerWeek = safeRatePerWeek(metric, current == null ? target : current);

        if (!"active".equalsIgnoreCase(status)) {
            verdict = "CLOSED"; label = "已结束"; message = "该目标已结束。"; advice = "";
        } else if (current != null && reached(current, target, startValue)) {
            verdict = "REACHED"; label = "已达成 🎉";
            message = String.format("当前 %.1f，已达到目标 %.1f。", current, target);
            advice = "建议设定新目标或转为维持阶段。";
        } else if (daysLeft < 0) {
            verdict = "EXPIRED"; label = "已过期";
            message = String.format("目标日期已过 %d 天，当前 %.1f，距离目标 %.1f。", -daysLeft, current == null ? Double.NaN : current, target);
            advice = "调整目标日期或目标值后重新评估。";
        } else if (pts.size() < 3) {
            verdict = "INSUFFICIENT"; label = "数据不足";
            message = "该指标记录不足 3 次，无法判断趋势。建议先每 2–3 天在固定时间测量并记录。";
            advice = "先积累 2 周数据，再回来查看预测。";
        } else if (current != null) {
            double requiredPerWeek = (target - current) / Math.max(daysLeft, 1) * 7;
            double absReq = Math.abs(requiredPerWeek);
            boolean opposite = slopePerWeek != null && requiredPerWeek != 0 && Math.signum(slopePerWeek) != Math.signum(requiredPerWeek) && Math.abs(slopePerWeek) > safePerWeek * 0.15;

            boolean onTrack = projected != null && reached(projected, target, current);
            if (onTrack) {
                verdict = "ON_TRACK"; label = "按当前趋势可达 ✅";
                message = String.format("按最近趋势（每周 %+.2f），到 %s 预计为 %.1f，可达成目标 %.1f。", nz(slopePerWeek), targetDate, projected, target);
                advice = "保持当前节奏，注意不要为追求速度过度节食或过量训练。";
            } else if (absReq <= safePerWeek) {
                verdict = "ACHIEVABLE"; label = "可达成（需保持）";
                message = String.format("距目标日期还有 %d 天，还需变化 %+.1f，折合每周 %+.2f；处于健康速度范围内（建议不超过每周 %.2f）。", daysLeft, target - current, requiredPerWeek, safePerWeek);
                advice = opposite && slopePerWeek != null
                        ? String.format("注意：最近趋势（每周 %+.2f）与目标方向相反，需要调整饮食/运动安排。", slopePerWeek)
                        : "当前速度要求不高，保持规律记录与作息即可。";
            } else if (absReq <= safePerWeek * 2.2) {
                verdict = "AGGRESSIVE"; label = "偏激进 ⚠️";
                message = String.format("要在 %d 天内达到 %.1f，需每周 %+.2f，高于建议上限（每周 %.2f）。", daysLeft, target, requiredPerWeek, safePerWeek);
                advice = "建议把目标日期往后顺延，或将目标调整为更温和的数值；过快减重/增重容易反弹并影响状态。";
            } else {
                verdict = "UNREALISTIC"; label = "不现实 ❌";
                message = String.format("要在 %d 天内达到 %.1f，需每周 %+.2f，远超健康速度（每周不超过 %.2f）。", daysLeft, target, requiredPerWeek, safePerWeek);
                advice = String.format("建议将目标日期延后，或把目标调整为接近每周 %+.2f 的水平。", Math.signum(target - current) * safePerWeek);
            }
            out.put("requiredPerWeek", round2(requiredPerWeek));
        } else {
            verdict = "INSUFFICIENT"; label = "数据不足"; message = "暂无测量数据。"; advice = "先记录一次当前数值。";
        }

        out.put("safePerWeek", round2(safePerWeek));
        out.put("verdict", verdict);
        out.put("verdictLabel", label);
        out.put("message", message);
        out.put("advice", advice);

        if (withSeries) {
            out.put("series", series);
            out.put("seriesMetric", series);
        }
        return out;
    }

    private static boolean reached(double value, double target, Double base) {
        if (base == null) return Math.abs(value - target) < 0.05;
        if (target < base) return value <= target;
        if (target > base) return value >= target;
        return Math.abs(value - target) < 0.05;
    }

    /** Maximum healthy weekly pace for this metric (spec: 0.7%/week for weight loss, 0.5%/week gain; 0.5 %-point/week for body fat). */
    private static double safeRatePerWeek(String metric, double value) {
        return switch (metric) {
            case "weight_kg" -> Math.max(0.25, value * 0.007);
            case "body_fat_pct" -> 0.5;
            case "waist_cm" -> 0.75;
            case "lean_mass_kg", "skeletal_muscle_kg" -> 0.2;
            case "resting_heart_rate" -> 3.0;
            case "vo2_max" -> 0.6;
            default -> Math.max(0.1, Math.abs(value) * 0.01);
        };
    }

    /** Ordinary least squares on [epochDay, value] points; returns [slopePerDay, intercept] or null. */
    public static double[] regression(List<double[]> pts) {
        if (pts == null || pts.size() < 3) return null;
        int n = pts.size();
        double sx = 0, sy = 0, sxx = 0, sxy = 0;
        double x0 = pts.get(0)[0];
        for (double[] p : pts) {
            double x = p[0] - x0, y = p[1];
            sx += x; sy += y; sxx += x * x; sxy += x * y;
        }
        double den = n * sxx - sx * sx;
        if (Math.abs(den) < 1e-9) return null;
        double slope = (n * sxy - sx * sy) / den;
        double intercept = (sy - slope * sx) / n;
        return new double[]{slope, intercept};
    }

    private static LocalDate coerceDate(Object o) {
        LocalDate d = RuleEngine.toLocalDate(o);
        return d == null ? LocalDate.now() : d;
    }

    private static double nz(Double d) { return d == null ? 0 : d; }

    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
