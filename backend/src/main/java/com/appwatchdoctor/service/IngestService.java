package com.appwatchdoctor.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.appwatchdoctor.domain.MetricCatalog;
import com.appwatchdoctor.repo.Db;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Accepts Health Auto Export REST payloads (export version 2, and older shapes) as well as a simple
 * {"samples":[...]} payload. Also parses Apple's "export.xml" stream (see {@link XmlImportService}).
 */
@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);

    private static final DateTimeFormatter[] OFFSET_FORMATS = new DateTimeFormatter[] {
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss Z"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS Z"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX"),
    };
    private static final DateTimeFormatter[] LOCAL_FORMATS = new DateTimeFormatter[] {
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
    };

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final Db db;
    private final RuleEngine ruleEngine;
    private final ObjectMapper mapper;

    public IngestService(Db db, RuleEngine ruleEngine, ObjectMapper mapper) {
        this.db = db;
        this.ruleEngine = ruleEngine;
        this.mapper = mapper;
    }

    public record IngestResult(int samples, int workouts, int sleep, int ecg, int dates) {}

    // ---------------------------------------------------------------- public entry

    public IngestResult ingest(long userId, JsonNode root, String clientHeader, boolean forceTest) {
        int samples = 0, workouts = 0, sleep = 0, ecg = 0;
        Set<LocalDate> touched = new HashSet<>();

        JsonNode data = (root.has("data") && root.get("data").isObject()) ? root.get("data") : root;

        // 1) HAE style metrics (also accommodates flat arrays of metric objects)
        JsonNode metrics = data.get("metrics");
        if (metrics == null && root.get("metrics") != null) metrics = root.get("metrics");
        if (metrics != null && metrics.isArray()) {
            for (JsonNode m : metrics) {
                String rawName = text(m, "name");
                if (rawName == null || rawName.isBlank()) continue;
                String units = text(m, "units");
                JsonNode pts = m.get("data");
                if (pts == null || !pts.isArray()) continue;
                if ("sleep_analysis".equalsIgnoreCase(rawName)) {
                    sleep += ingestSleep(userId, pts, forceTest, touched);
                    continue;
                }
                if ("blood_pressure".equalsIgnoreCase(rawName)) {
                    for (JsonNode p : pts) {
                        LocalDateTime ts = firstDate(p, "date", "startDate", "start");
                        if (ts == null) continue;
                        Double sys = number(p.get("systolic"));
                        Double dia = number(p.get("diastolic"));
                        if (sys != null) { db.upsertSample(userId, "systolic", ts, sys, null, null, "mmHg", "hae", forceTest); samples++; touched.add(ts.toLocalDate()); }
                        if (dia != null) { db.upsertSample(userId, "diastolic", ts, dia, null, null, "mmHg", "hae", forceTest); samples++; touched.add(ts.toLocalDate()); }
                    }
                    continue;
                }
                String metric = MetricCatalog.haeNameToCode(rawName);
                for (JsonNode p : pts) {
                    LocalDateTime ts = firstDate(p, "date", "startDate", "start");
                    if (ts == null) continue;
                    Double vMin = null, vMax = null, v;
                    if (p.has("Avg") || p.has("avg")) {
                        v = firstNumber(p, "Avg", "avg");
                        vMin = firstNumber(p, "Min", "min");
                        vMax = firstNumber(p, "Max", "max");
                        if (v == null) v = vMax != null ? vMax : vMin;
                    } else {
                        v = firstNumber(p, "qty", "value", "avg");
                    }
                    if (v == null) continue;
                    double[] norm = normalize(metric, v, units);
                    double[] normMin = vMin == null ? null : normalize(metric, vMin, units);
                    double[] normMax = vMax == null ? null : normalize(metric, vMax, units);
                    db.upsertSample(userId, metric, ts, norm[0], normMin == null ? null : normMin[0], normMax == null ? null : normMax[0],
                            canonicalUnit(metric, units), "hae", forceTest);
                    samples++;
                    touched.add(ts.toLocalDate());
                }
            }
        }

        // 2) HAE style workouts
        JsonNode wks = data.get("workouts");
        if (wks != null && wks.isArray()) {
            for (JsonNode w : wks) {
                workouts += ingestWorkout(userId, w, forceTest, touched, true);
            }
        }

        // 3) HAE style ecg
        JsonNode ecgs = data.get("ecg");
        if (ecgs != null && ecgs.isArray()) {
            for (JsonNode e : ecgs) {
                ecg += ingestEcg(userId, e, forceTest, touched);
            }
        }

        // 4) simple format: {"samples":[{metric,value,ts,unit,min,max,source}], "workouts":[{name,start,end,...}]}
        JsonNode simple = root.get("samples");
        if (simple != null && simple.isArray()) {
            for (JsonNode p : simple) {
                String metric = text(p, "metric");
                if (metric == null) metric = text(p, "type");
                if (metric == null) continue;
                metric = MetricCatalog.haeNameToCode(metric);
                LocalDateTime ts = firstDate(p, "ts", "date", "start");
                if (ts == null) continue;
                Double v = firstNumber(p, "value", "qty");
                if (v == null) continue;
                String unit = text(p, "unit");
                boolean isTest = forceTest || bool(p, "test");
                double[] norm = normalize(metric, v, unit);
                Double mn = firstNumber(p, "min"), mx = firstNumber(p, "max");
                String src = text(p, "source");
                if (src == null) src = "simple";
                db.upsertSample(userId, metric, ts, norm[0],
                        mn == null ? null : normalize(metric, mn, unit)[0],
                        mx == null ? null : normalize(metric, mx, unit)[0],
                        canonicalUnit(metric, unit), src, isTest);
                samples++;
                touched.add(ts.toLocalDate());
            }
        }
        if (root.has("workouts") && root.get("workouts").isArray() && root.get("workouts") != wks) {
            for (JsonNode w : root.get("workouts")) {
                workouts += ingestWorkout(userId, w, forceTest, touched, false);
            }
        }

        // 5) simple sleep sessions: {"sleep":[{"night":"2026-12-27","asleepMin":420,"deepMin":60,"remMin":90,"coreMin":270,...}]}
        JsonNode sleepArr = root.get("sleep");
        if (sleepArr != null && sleepArr.isArray()) {
            for (JsonNode s : sleepArr) {
                LocalDate night = null;
                LocalDateTime end = firstDate(s, "sleepEnd", "end");
                if (end != null) night = end.toLocalDate();
                if (night == null) {
                    String nd = text(s, "night");
                    if (nd != null) night = LocalDate.parse(nd);
                }
                if (night == null) continue;
                LocalDateTime start = firstDate(s, "sleepStart", "start");
                db.upsertSleep(userId, night, start, end,
                        firstNumber(s, "inBedMin", "inBed"), firstNumber(s, "asleepMin", "asleep"),
                        firstNumber(s, "remMin", "rem"), firstNumber(s, "deepMin", "deep"),
                        firstNumber(s, "coreMin", "core"), firstNumber(s, "awakeMin", "awake"),
                        "hae", forceTest);
                sleep++;
                touched.add(night);
            }
        }

        // log sections we don't understand (helps diagnose HAE data-type mismatches)
        try {
            java.util.Set<String> known = java.util.Set.of("metrics", "workouts", "ecg", "symptoms", "heartRateNotifications",
                    "stateOfMind", "cycleTracking", "medications", "samples", "sleep");
            java.util.List<String> unknown = new ArrayList<>();
            java.util.Iterator<String> names = data.fieldNames();
            while (names.hasNext()) {
                String k = names.next();
                if (!known.contains(k)) unknown.add(k);
            }
            if (!unknown.isEmpty()) log.warn("ingest payload contains unhandled sections: {}", unknown);
        } catch (Exception ignore) {
        }

        String source = clientHeader != null && !clientHeader.isBlank() ? clientHeader : "hae";
        db.insertIngestLog(userId, source, samples, workouts, sleep, ecg, "ok", null);

        // evaluate rules for touched days (dedupe by day)
        for (LocalDate d : touched) {
            try {
                ruleEngine.evaluate(userId, d, forceTest, !forceTest);
            } catch (Exception e) {
                log.warn("rule evaluation failed for {}: {}", d, e.getMessage());
            }
        }
        return new IngestResult(samples, workouts, sleep, ecg, touched.size());
    }

    // ---------------------------------------------------------------- sleep

    private int ingestSleep(long userId, JsonNode pts, boolean forceTest, Set<LocalDate> touched) {
        int count = 0;
        // Aggregated nights: presence of totalSleep / asleep
        Map<LocalDate, double[]> agg = new LinkedHashMap<>(); // night -> [inBed, asleep, rem, deep, core, awake]
        Map<LocalDate, LocalDateTime[]> times = new LinkedHashMap<>();

        for (JsonNode p : pts) {
            if (p.has("totalSleep") || p.has("asleep") || p.has("inBed")) {
                LocalDateTime end = firstDate(p, "sleepEnd", "date", "end");
                LocalDateTime start = firstDate(p, "sleepStart", "start");
                LocalDate night = end != null ? end.toLocalDate() : firstDate(p, "date", "startDate") != null ? firstDate(p, "date", "startDate").toLocalDate() : null;
                if (night == null) continue;
                double inBed = orZero(firstNumber(p, "inBed")) * 60;
                double asleep = orZero(firstNumber(p, "asleep"));
                double totalSleep = orZero(firstNumber(p, "totalSleep"));
                double core = orZero(firstNumber(p, "core")) * 60;
                double deep = orZero(firstNumber(p, "deep")) * 60;
                double rem = orZero(firstNumber(p, "rem")) * 60;
                double asleepMin = asleep > 0 ? asleep * 60 : totalSleep * 60;
                double awake = inBed > 0 && asleepMin <= inBed ? inBed - asleepMin : 0;
                db.upsertSleep(userId, night, start, end, inBed > 0 ? inBed : null, asleepMin > 0 ? asleepMin : null,
                        rem > 0 ? rem : null, deep > 0 ? deep : null, core > 0 ? core : null, awake > 0 ? awake : null, "hae", forceTest);
                count++;
                touched.add(night);
            } else if (p.has("startDate") && p.has("endDate")) {
                // Unaggregated stage segments
                LocalDateTime s = firstDate(p, "startDate");
                LocalDateTime e = firstDate(p, "endDate");
                if (s == null || e == null) continue;
                String stage = text(p, "value");
                if (stage == null) stage = text(p, "stage");
                double mins;
                Double qty = firstNumber(p, "qty");
                mins = qty != null ? qty * 60 : java.time.Duration.between(s, e).toMinutes();
                if (mins <= 0) continue;
                LocalDateTime sleepEnd = firstDate(p, "sleepEnd");
                LocalDate night = (sleepEnd != null ? sleepEnd : e).toLocalDate();
                double[] acc = agg.computeIfAbsent(night, k -> new double[6]);
                LocalDateTime[] t = times.computeIfAbsent(night, k -> new LocalDateTime[2]);
                if (sleepEnd != null) t[1] = sleepEnd;
                LocalDateTime sleepStart = firstDate(p, "sleepStart");
                if (sleepStart != null) t[0] = sleepStart;
                else if (t[0] == null) t[0] = s;
                double inBed = orZero(firstNumber(p, "inBed")) * 60;
                if (inBed > 0 && acc[0] == 0) acc[0] = inBed;
                String st = stage == null ? "" : stage.trim().toLowerCase();
                switch (st) {
                    case "core" -> acc[4] += mins;
                    case "deep" -> acc[3] += mins;
                    case "rem" -> acc[2] += mins;
                    case "awake" -> acc[5] += mins;
                    case "in bed", "inbed" -> acc[0] += mins;
                    case "asleep", "asleepunspecified", "unspecified", "sleeping" -> acc[4] += mins;
                    default -> { /* ignore unknown stage */ }
                }
            }
        }
        for (var en : agg.entrySet()) {
            double[] a = en.getValue();
            double asleep = a[2] + a[3] + a[4];
            db.upsertSleep(userId, en.getKey(), times.get(en.getKey())[0], times.get(en.getKey())[1],
                    a[0] > 0 ? a[0] : null, asleep > 0 ? asleep : null,
                    a[2] > 0 ? a[2] : null, a[3] > 0 ? a[3] : null, a[4] > 0 ? a[4] : null,
                    a[5] > 0 ? a[5] : null, "hae", forceTest);
            count++;
            touched.add(en.getKey());
        }
        return count;
    }

    // ---------------------------------------------------------------- workouts

    private int ingestWorkout(long userId, JsonNode w, boolean forceTest, Set<LocalDate> touched, boolean hae) {
        String name = text(w, "name");
        if (name == null) name = text(w, "activityType");
        if (name == null) name = text(w, "workoutActivityType");
        LocalDateTime start = firstDate(w, "start", "startDate", "start_ts");
        LocalDateTime end = firstDate(w, "end", "endDate", "end_ts");
        if (start == null) return 0;
        Double durationS = firstNumber(w, "duration", "durationS");
        if (durationS == null && end != null) durationS = (double) java.time.Duration.between(start, end).getSeconds();
        if (end == null && durationS != null) end = start.plusSeconds(durationS.longValue());

        String id = text(w, "id");
        if (id == null) id = (name == null ? "workout" : name) + "@" + start;

        Double distanceKm = quantityToKm(w.get("distance"));
        if (distanceKm == null) distanceKm = firstNumber(w, "distanceKm", "distance_km");
        Double activeEnergy = quantityToKcal(firstNonNull(w.get("activeEnergyBurned"), w.get("activeEnergy")));
        if (activeEnergy == null) activeEnergy = firstNumber(w, "activeEnergy", "kcal");

        Double avgHr = null, maxHr = null, minHr = null;
        JsonNode hr = w.get("heartRate");
        if (hr != null && hr.isObject()) {
            avgHr = quantityNumber(hr.get("avg"));
            maxHr = quantityNumber(hr.get("max"));
            minHr = quantityNumber(hr.get("min"));
        }
        if (avgHr == null) avgHr = quantityNumber(w.get("avgHeartRate"));
        if (avgHr == null) avgHr = firstNumber(w, "avgHr", "avg_hr");
        if (maxHr == null) maxHr = quantityNumber(w.get("maxHeartRate"));
        if (maxHr == null) maxHr = firstNumber(w, "maxHr", "max_hr");
        if (minHr == null) minHr = firstNumber(w, "minHr", "min_hr");

        boolean isTest = forceTest || bool(w, "test");
        db.upsertWorkout(userId, id, name, start, end, durationS, distanceKm, activeEnergy, avgHr, maxHr, minHr,
                text(w, "location"), isTest);
        touched.add(start.toLocalDate());
        return 1;
    }

    // ---------------------------------------------------------------- ecg

    private int ingestEcg(long userId, JsonNode e, boolean forceTest, Set<LocalDate> touched) {
        LocalDateTime at = firstDate(e, "date", "start", "recordedAt", "recorded_at", "startDate");
        if (at == null) return 0;
        String cls = text(e, "classification");
        if (cls == null) cls = text(e, "value");
        if (cls == null) cls = "Unknown";
        Double avgHr = quantityNumber(firstNonNull(e.get("averageHeartRate"), e.get("avgHr"), e.get("avgHeartRate")));
        Double dur = firstNumber(e, "duration", "durationS");
        String symptoms = text(e, "symptoms");
        boolean isTest = forceTest || bool(e, "test");
        db.upsertEcg(userId, at, cls, avgHr, dur, symptoms, "hae", isTest);
        touched.add(at.toLocalDate());
        return 1;
    }

    // ---------------------------------------------------------------- helpers

    private static double orZero(Double d) { return d == null ? 0 : d; }

    public static double[] normalize(String metric, double v, String unit) {
        String u = unit == null ? "" : unit.trim().toLowerCase();
        if (metric == null) return new double[]{v};
        switch (metric) {
            case "oxygen_saturation", "body_fat_pct", "atrial_fibrillation_burden" -> {
                if (v <= 1.5 && v > 0) return new double[]{v * 100};
            }
            case "weight_kg", "lean_mass_kg", "skeletal_muscle_kg" -> {
                if (u.equals("lb") || u.equals("lbs")) return new double[]{v * 0.45359237};
            }
            case "distance_km" -> {
                if (u.equals("mi") || u.equals("mile") || u.equals("miles")) return new double[]{v * 1.609344};
                if (u.equals("m") || u.equals("meter") || u.equals("meters")) return new double[]{v / 1000.0};
            }
            case "wrist_temp_c" -> {
                if (u.equals("degf") || u.equals("f") || u.equals("°f")) return new double[]{(v - 32) * 5.0 / 9.0};
            }
            default -> { }
        }
        return new double[]{v};
    }

    public static String canonicalUnit(String metric, String givenUnit) {
        MetricCatalog.MetricDef def = MetricCatalog.get(metric);
        String unit = def != null ? def.unit() : (givenUnit == null ? "" : givenUnit);
        if (unit.length() > 32) unit = unit.substring(0, 32);
        return unit;
    }

    private static Double quantityNumber(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (n.isNumber()) return n.asDouble();
        if (n.isTextual()) {
            try { return Double.parseDouble(n.asText().trim()); } catch (Exception e) { return null; }
        }
        if (n.isObject()) return firstNumber(n, "qty", "value", "avg");
        return null;
    }

    private static Double quantityToKm(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (n.isNumber()) return n.asDouble();
        if (n.isObject()) {
            Double q = firstNumber(n, "qty", "value");
            String u = text(n, "units");
            if (q == null) return null;
            if (u != null && (u.toLowerCase().contains("mi"))) return q * 1.609344;
            if (u != null && u.equalsIgnoreCase("m")) return q / 1000.0;
            return q;
        }
        return null;
    }

    private static Double quantityToKcal(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (n.isNumber()) return n.asDouble();
        if (n.isObject()) return firstNumber(n, "qty", "value");
        return null;
    }

    public static String text(JsonNode n, String field) {
        if (n == null) return null;
        JsonNode v = n.get(field);
        if (v == null || v.isNull()) return null;
        return v.asText();
    }

    private static boolean bool(JsonNode n, String field) {
        if (n == null) return false;
        JsonNode v = n.get(field);
        return v != null && v.asBoolean(false);
    }

    private static JsonNode firstNonNull(JsonNode... arr) {
        for (JsonNode n : arr) if (n != null && !n.isNull()) return n;
        return null;
    }

    public static Double firstNumber(JsonNode n, String... fields) {
        if (n == null) return null;
        for (String f : fields) {
            JsonNode v = n.get(f);
            if (v == null || v.isNull()) continue;
            if (v.isNumber()) return v.asDouble();
            if (v.isTextual()) {
                try { return Double.parseDouble(v.asText().trim()); } catch (Exception ignore) {}
            }
        }
        return null;
    }

    private static Double number(JsonNode v) {
        if (v == null || v.isNull()) return null;
        if (v.isNumber()) return v.asDouble();
        if (v.isTextual()) {
            try { return Double.parseDouble(v.asText().trim()); } catch (Exception e) { return null; }
        }
        return null;
    }

    private static LocalDateTime firstDate(JsonNode n, String... fields) {
        if (n == null) return null;
        for (String f : fields) {
            String s = text(n, f);
            if (s != null && !s.isBlank()) {
                LocalDateTime t = parseDateTime(s);
                if (t != null) return t;
            }
        }
        return null;
    }

    public static LocalDateTime parseDateTime(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        // date only
        if (s.length() == 10 && s.charAt(4) == '-' && s.charAt(7) == '-') {
            try { return LocalDate.parse(s).atStartOfDay(); } catch (Exception ignore) {}
        }
        for (DateTimeFormatter f : OFFSET_FORMATS) {
            try {
                return OffsetDateTime.parse(s, f).atZoneSameInstant(ZONE).toLocalDateTime();
            } catch (Exception ignore) {}
        }
        // timestamps with trailing 'Z'
        try {
            return OffsetDateTime.parse(s).atZoneSameInstant(ZONE).toLocalDateTime();
        } catch (Exception ignore) {}
        for (DateTimeFormatter f : LOCAL_FORMATS) {
            try { return LocalDateTime.parse(s, f); } catch (Exception ignore) {}
        }
        return null;
    }

    public List<LocalDate> touchedDates(JsonNode root) {
        List<LocalDate> out = new ArrayList<>();
        JsonNode data = (root.has("data") && root.get("data").isObject()) ? root.get("data") : root;
        JsonNode metrics = data.get("metrics");
        if (metrics != null && metrics.isArray()) {
            for (JsonNode m : metrics) {
                JsonNode pts = m.get("data");
                if (pts == null || !pts.isArray()) continue;
                for (JsonNode p : pts) {
                    LocalDateTime ts = firstDate(p, "date", "startDate", "start", "sleepEnd");
                    if (ts != null) out.add(ts.toLocalDate());
                }
            }
        }
        return out;
    }
}
