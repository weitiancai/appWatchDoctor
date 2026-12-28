package com.appwatchdoctor.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.appwatchdoctor.repo.Db;

/**
 * Deterministic rule engine: personal baselines (median + MAD) and a handful of clinically-motivated
 * rules. Runs before any LLM so that numbers are reproducible and the model only explains.
 */
@Service
public class RuleEngine {

    public record DayPoint(LocalDate date, double avg, double min, double max, long count) {}
    public record Finding(String ruleId, String severity, String metric, String title, String detail, Double z) {}

    private final Db db;
    private final PushService pushService;

    public RuleEngine(Db db, PushService pushService) {
        this.db = db;
        this.pushService = pushService;
    }

    /** Evaluate all rules for one day, replace stored findings, and push new orange/red ones. */
    public List<Finding> evaluate(long userId, LocalDate day, boolean test, boolean push) {
        List<Finding> findings = compute(userId, day);

        db.deleteFindingsForDay(userId, day);
        for (Finding f : findings) {
            db.insertFinding(userId, day, f.ruleId(), f.severity(), f.metric(), f.title(), f.detail(), f.z(), test);
        }
        if (push) {
            for (Finding f : findings) {
                if ("orange".equals(f.severity()) || "red".equals(f.severity())) {
                    try {
                        pushService.pushAnomaly(userId, day, f);
                    } catch (Exception ignore) {
                    }
                }
            }
        }
        return findings;
    }

    public List<Finding> compute(long userId, LocalDate day) {
        List<Finding> out = new ArrayList<>();
        Map<String, Map<LocalDate, DayPoint>> cache = new HashMap<>();

        Map<LocalDate, DayPoint> rhr = series(userId, "resting_heart_rate", day.minusDays(70), day, cache);
        Map<LocalDate, DayPoint> hrv = series(userId, "hrv_sdnn", day.minusDays(70), day, cache);
        Map<LocalDate, DayPoint> spo2 = series(userId, "oxygen_saturation", day.minusDays(45), day, cache);
        Map<LocalDate, DayPoint> rr = series(userId, "respiratory_rate", day.minusDays(45), day, cache);
        Map<LocalDate, DayPoint> vo2 = series(userId, "vo2_max", day.minusDays(120), day, cache);
        Map<LocalDate, DayPoint> energy = series(userId, "active_energy", day.minusDays(45), day, cache);
        Map<LocalDate, DayPoint> weight = series(userId, "weight_kg", day.minusDays(45), day, cache);

        // ---- resting heart rate rise / high
        DayPoint rhrToday = rhr.get(day);
        if (rhrToday != null) {
            double[] b = baseline(rhr, day.minusDays(28), day.minusDays(1));
            if (b[2] >= 5) {
                double z = z(rhrToday.avg(), b[0], b[1]);
                double diff = rhrToday.avg() - b[0];
                if (diff >= 5) {
                    out.add(new Finding("RHR_RISE", "yellow", "resting_heart_rate",
                            String.format("静息心率较基线升高 %.0f bpm", diff),
                            String.format("今日静息心率 %.0f bpm，过去 28 天基线中位数 %.0f bpm。持续偏高常见于疲劳、睡眠不足、饮酒、感染早期或训练过量。",
                                    rhrToday.avg(), b[0]), z));
                }
            }
            if (rhrToday.avg() > 100) {
                out.add(new Finding("RHR_HIGH", "orange", "resting_heart_rate",
                        String.format("静息心率偏高（%.0f bpm）", rhrToday.avg()),
                        String.format("今日静息心率 %.0f bpm，超过 100 bpm。若非运动、发热或情绪紧张所致，建议静坐复测；持续偏高或伴心悸、胸闷、头晕请及时就诊。", rhrToday.avg()), null));
            }
        }

        // ---- HRV drop
        DayPoint hrvToday = hrv.get(day);
        double[] hrvBase = baseline(hrv, day.minusDays(28), day.minusDays(1));
        if (hrvToday != null && hrvBase[2] >= 5) {
            double z = z(hrvToday.avg(), hrvBase[0], hrvBase[1]);
            if (hrvToday.avg() < hrvBase[0] * 0.72) {
                out.add(new Finding("HRV_DROP", "yellow", "hrv_sdnn",
                        "HRV 明显低于个人基线",
                        String.format("今日 HRV %.0f ms，基线中位数 %.0f ms（约为基线的 %.0f%%）。单次偏低意义有限，连续多日偏低提示恢复不足或压力较大。",
                                hrvToday.avg(), hrvBase[0], hrvBase[0] > 0 ? hrvToday.avg() / hrvBase[0] * 100 : 0), z));
            }
        }

        // ---- SpO2 low (any sample below 90) / trend
        DayPoint spo2Today = spo2.get(day);
        if (spo2Today != null) {
            if (spo2Today.min() < 90) {
                out.add(new Finding("SPO2_LOW", "orange", "oxygen_saturation",
                        String.format("血氧饱和度最低 %.0f%%", spo2Today.min()),
                        String.format("今日出现低于 90%% 的血氧读数（最低 %.0f%%）。Apple Watch 血氧为消费级估算，可能受佩戴松紧、睡姿、末梢循环影响。请复测；若反复出现或伴气短、胸闷、打鼾憋醒，建议就医评估。", spo2Today.min()), null));
            }
            double[] recent = windowMedian(spo2, day.minusDays(6), day);
            double[] prior = windowMedian(spo2, day.minusDays(27), day.minusDays(7));
            if (recent[1] >= 3 && prior[1] >= 5 && prior[0] - recent[0] >= 2.0) {
                out.add(new Finding("SPO2_TREND", "yellow", "oxygen_saturation",
                        "血氧 7 天中位数下降",
                        String.format("近 7 天血氧中位数 %.1f%%，此前 21 天中位数 %.1f%%。建议关注睡眠质量与呼吸情况。", recent[0], prior[0]), null));
            }
        }

        // ---- respiratory rate up
        double[] rr7 = windowMean(rr, day.minusDays(6), day);
        double[] rrPrior = windowMean(rr, day.minusDays(27), day.minusDays(7));
        if (rr7[1] >= 3 && rrPrior[1] >= 5 && rr7[0] - rrPrior[0] >= 2.0) {
            out.add(new Finding("RR_UP", "orange", "respiratory_rate",
                    "睡眠呼吸频率升高",
                    String.format("近 7 天睡眠呼吸频率均值 %.1f 次/分，此前为 %.1f 次/分。可能与发热、呼吸道感染、饮酒或睡眠呼吸问题有关；若持续或伴咳嗽发热请就医。", rr7[0], rrPrior[0]), null));
        }

        // ---- sleep short
        List<Map<String, Object>> sleepRows = db.sleepRange(userId, day, day);
        if (!sleepRows.isEmpty()) {
            Object am = sleepRows.get(0).get("ASLEEP_MIN");
            if (am instanceof Number n && n.doubleValue() > 0 && n.doubleValue() < 360) {
                out.add(new Finding("SLEEP_SHORT", "yellow", "sleep_asleep_min",
                        String.format("睡眠不足（%.1f 小时）", n.doubleValue() / 60.0),
                        String.format("前一晚实际睡眠 %.0f 分钟，低于 6 小时。偶尔一次无需紧张，连续出现会抬高静息心率、降低 HRV。", n.doubleValue()), null));
            }
        }

        // ---- AFib ECG
        for (Map<String, Object> e : db.ecgList(userId, 200)) {
            Object at = e.get("RECORDED_AT");
            if (at == null) continue;
            LocalDate d = at instanceof java.sql.Timestamp ts ? ts.toLocalDateTime().toLocalDate() : null;
            if (d == null || !d.equals(day)) continue;
            String cls = String.valueOf(e.get("CLASSIFICATION")).toLowerCase();
            if (cls.contains("atrial") || cls.contains("房颤") || cls.contains("afib")) {
                out.add(new Finding("AFIB_ECG", "red", "heart_rate",
                        "心电图提示心房颤动",
                        "Apple Watch 心电图记录分类为心房颤动（AFib）。单导联心电不能替代医院 12 导联心电图，但这是需要重视的信号：请尽快到心内科就诊评估，期间避免剧烈运动与饮酒。如伴胸痛、晕厥、明显气促请立即就医。", null));
                break;
            }
        }

        // ---- AFib burden
        DayPoint af = series(userId, "atrial_fibrillation_burden", day.minusDays(3), day, cache).get(day);
        if (af != null && af.avg() > 5.0) {
            out.add(new Finding("AFIB_BURDEN", "orange", "atrial_fibrillation_burden",
                    String.format("房颤负荷 %.1f%%", af.avg()),
                    "房颤负荷反映统计周期内处于心房颤动的时间占比。数值偏高建议心内科评估。", null));
        }

        // ---- training overload (acute:chronic workload ratio + HRV)
        double[] acute = windowMean(energy, day.minusDays(6), day);
        double[] chronic = windowMean(energy, day.minusDays(27), day.minusDays(7));
        if (acute[1] >= 3 && chronic[1] >= 5 && chronic[0] > 0) {
            double acwr = acute[0] / chronic[0];
            if (acwr > 1.45 && hrvToday != null && hrvBase[2] >= 5 && hrvToday.avg() < hrvBase[0]) {
                out.add(new Finding("OVERLOAD", "orange", "active_energy",
                        String.format("训练负荷骤增（ACWR %.2f）", acwr),
                        String.format("近 7 天日均活动能量是此前 21 天的 %.2f 倍，同时 HRV 低于基线。建议安排 1–2 天低强度恢复，避免连续高强度。", acwr), null));
            }
        }

        // ---- VO2max decline
        double[] vo2Recent = windowMedian(vo2, day.minusDays(29), day);
        double[] vo2Prior = windowMedian(vo2, day.minusDays(59), day.minusDays(30));
        if (vo2Recent[1] >= 4 && vo2Prior[1] >= 4 && vo2Prior[0] - vo2Recent[0] >= 2.0) {
            out.add(new Finding("VO2_DECLINE", "yellow", "vo2_max",
                    "最大摄氧量（心肺适能）下降",
                    String.format("近 30 天 VO₂max 中位数 %.1f，此前 30 天为 %.1f（mL/kg/min）。若近期缺乏有氧运动或体重上升，可通过每周 2–3 次中等强度有氧改善。", vo2Recent[0], vo2Prior[0]), null));
        }

        // ---- weight shift
        double[] wRecent = windowMedian(weight, day.minusDays(6), day);
        double[] wPrior = windowMedian(weight, day.minusDays(27), day.minusDays(7));
        if (wRecent[1] >= 2 && wPrior[1] >= 2 && Math.abs(wRecent[0] - wPrior[0]) >= 2.0) {
            double diff = wRecent[0] - wPrior[0];
            out.add(new Finding("WEIGHT_CHANGE", "yellow", "weight_kg",
                    String.format("体重较前变化 %+.1f kg", diff),
                    String.format("近 7 天体重中位数 %.1f kg，此前 21 天为 %.1f kg。非刻意的短期明显体重变化建议记录饮食与水肿情况，必要时咨询医生。", wRecent[0], wPrior[0]), null));
        }

        return out;
    }

    // ---------------------------------------------------------------- stats helpers

    private Map<LocalDate, DayPoint> series(long userId, String metric, LocalDate from, LocalDate to, Map<String, Map<LocalDate, DayPoint>> cache) {
        return cache.computeIfAbsent(metric + "|" + from + "|" + to, k -> {
            Map<LocalDate, DayPoint> map = new HashMap<>();
            for (Map<String, Object> row : db.dailySeries(userId, metric, from, to)) {
                LocalDate d = toLocalDate(row.get("D"));
                if (d == null) continue;
                double avg = num(row.get("AVG"), 0), min = num(row.get("MIN"), 0), max = num(row.get("MAX"), 0);
                long cnt = (long) num(row.get("CNT"), 0);
                map.put(d, new DayPoint(d, avg, min, max, cnt));
            }
            return map;
        });
    }

    public static LocalDate toLocalDate(Object o) {
        if (o == null) return null;
        if (o instanceof java.sql.Date d) return d.toLocalDate();
        if (o instanceof LocalDate d) return d;
        if (o instanceof java.sql.Timestamp t) return t.toLocalDateTime().toLocalDate();
        if (o instanceof LocalDateTime t) return t.toLocalDate();
        if (o instanceof String s) return LocalDate.parse(s.substring(0, 10));
        return null;
    }

    private static double num(Object o, double def) {
        return o instanceof Number n ? n.doubleValue() : def;
    }

    /** returns [median, mad, n] over daily averages in [from, to] */
    public static double[] baseline(Map<LocalDate, DayPoint> series, LocalDate from, LocalDate to) {
        List<Double> vals = new ArrayList<>();
        for (var en : series.entrySet()) {
            if (!en.getKey().isBefore(from) && !en.getKey().isAfter(to)) vals.add(en.getValue().avg());
        }
        double med = median(vals);
        return new double[]{med, mad(vals, med), vals.size()};
    }

    /** returns [median, n] */
    public static double[] windowMedian(Map<LocalDate, DayPoint> series, LocalDate from, LocalDate to) {
        List<Double> vals = new ArrayList<>();
        for (var en : series.entrySet()) {
            if (!en.getKey().isBefore(from) && !en.getKey().isAfter(to)) vals.add(en.getValue().avg());
        }
        return new double[]{median(vals), vals.size()};
    }

    /** returns [mean, n] */
    public static double[] windowMean(Map<LocalDate, DayPoint> series, LocalDate from, LocalDate to) {
        List<Double> vals = new ArrayList<>();
        for (var en : series.entrySet()) {
            if (!en.getKey().isBefore(from) && !en.getKey().isAfter(to)) vals.add(en.getValue().avg());
        }
        if (vals.isEmpty()) return new double[]{0, 0};
        double sum = 0;
        for (double v : vals) sum += v;
        return new double[]{sum / vals.size(), vals.size()};
    }

    public static double median(List<Double> vals) {
        if (vals == null || vals.isEmpty()) return 0;
        List<Double> c = new ArrayList<>(vals);
        java.util.Collections.sort(c);
        int n = c.size();
        return n % 2 == 1 ? c.get(n / 2) : (c.get(n / 2 - 1) + c.get(n / 2)) / 2.0;
    }

    public static double mad(List<Double> vals, double med) {
        if (vals == null || vals.isEmpty()) return 0;
        List<Double> dev = new ArrayList<>();
        for (double v : vals) dev.add(Math.abs(v - med));
        return median(dev);
    }

    private static double z(double x, double med, double mad) {
        if (mad <= 0) return 0;
        return 0.6745 * (x - med) / mad;
    }
}
