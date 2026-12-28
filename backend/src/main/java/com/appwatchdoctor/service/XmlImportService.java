package com.appwatchdoctor.service;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.appwatchdoctor.repo.Db;

/**
 * Streams Apple Health "export.xml" (the file from 健康 App → 导出所有健康数据) and imports the
 * quantity records produced by Apple Watch (plus sleep stage records), in batches.
 * ECG waveform CSVs and category data other than sleep are skipped.
 */
@Service
public class XmlImportService {

    private static final Logger log = LoggerFactory.getLogger(XmlImportService.class);

    private static final Map<String, String> HK_MAP = new HashMap<>();

    static {
        HK_MAP.put("HKQuantityTypeIdentifierHeartRate", "heart_rate");
        HK_MAP.put("HKQuantityTypeIdentifierRestingHeartRate", "resting_heart_rate");
        HK_MAP.put("HKQuantityTypeIdentifierHeartRateVariabilitySDNN", "hrv_sdnn");
        HK_MAP.put("HKQuantityTypeIdentifierWalkingHeartRateAverage", "walking_heart_rate");
        HK_MAP.put("HKQuantityTypeIdentifierHeartRateRecoveryOneMinute", "heart_rate_recovery");
        HK_MAP.put("HKQuantityTypeIdentifierOxygenSaturation", "oxygen_saturation");
        HK_MAP.put("HKQuantityTypeIdentifierRespiratoryRate", "respiratory_rate");
        HK_MAP.put("HKQuantityTypeIdentifierVO2Max", "vo2_max");
        HK_MAP.put("HKQuantityTypeIdentifierStepCount", "step_count");
        HK_MAP.put("HKQuantityTypeIdentifierActiveEnergyBurned", "active_energy");
        HK_MAP.put("HKQuantityTypeIdentifierBasalEnergyBurned", "basal_energy");
        HK_MAP.put("HKQuantityTypeIdentifierAppleExerciseTime", "exercise_minutes");
        HK_MAP.put("HKQuantityTypeIdentifierDistanceWalkingRunning", "distance_km");
        HK_MAP.put("HKQuantityTypeIdentifierDistanceCycling", "cycling_distance_km");
        HK_MAP.put("HKQuantityTypeIdentifierAppleStandTime", "stand_minutes");
        HK_MAP.put("HKQuantityTypeIdentifierPhysicalEffort", "physical_effort");
        HK_MAP.put("HKQuantityTypeIdentifierStairAscentSpeed", "stair_speed_up");
        HK_MAP.put("HKQuantityTypeIdentifierStairDescentSpeed", "stair_speed_down");
        HK_MAP.put("HKQuantityTypeIdentifierWalkingAsymmetryPercentage", "walking_asymmetry_pct");
        HK_MAP.put("HKQuantityTypeIdentifierWalkingDoubleSupportPercentage", "walking_double_support_pct");
        HK_MAP.put("HKQuantityTypeIdentifierWalkingSpeed", "walking_speed");
        HK_MAP.put("HKQuantityTypeIdentifierWalkingStepLength", "walking_step_length");
        HK_MAP.put("HKQuantityTypeIdentifierFlightsClimbed", "flights_climbed");
        HK_MAP.put("HKQuantityTypeIdentifierBodyMass", "weight_kg");
        HK_MAP.put("HKQuantityTypeIdentifierBodyFatPercentage", "body_fat_pct");
        HK_MAP.put("HKQuantityTypeIdentifierLeanBodyMass", "lean_mass_kg");
        HK_MAP.put("HKQuantityTypeIdentifierWaistCircumference", "waist_cm");
        HK_MAP.put("HKQuantityTypeIdentifierAtrialFibrillationBurden", "atrial_fibrillation_burden");
        HK_MAP.put("HKQuantityTypeIdentifierAppleSleepingWristTemperature", "wrist_temp_c");
        HK_MAP.put("HKQuantityTypeIdentifierEnvironmentalAudioExposure", "audio_exposure");
        HK_MAP.put("HKQuantityTypeIdentifierHeadphoneAudioExposure", "headphone_audio");
        HK_MAP.put("HKQuantityTypeIdentifierSleepingBreathingDisturbances", "breathing_disturbances");
        HK_MAP.put("HKQuantityTypeIdentifierAppleSleepingBreathingDisturbances", "breathing_disturbances");
    }

    private static final String SLEEP_TYPE = "HKCategoryTypeIdentifierSleepAnalysis";
    private static final int BATCH_SIZE = 2000;

    private final Db db;
    private final RuleEngine ruleEngine;

    public XmlImportService(Db db, RuleEngine ruleEngine) {
        this.db = db;
        this.ruleEngine = ruleEngine;
    }

    public Map<String, Object> importXml(long userId, InputStream in) throws Exception {
        return importXml(userId, in, false);
    }

    public Map<String, Object> importXml(long userId, InputStream in, boolean replace) throws Exception {
        if (replace) {
            db.deleteXmlData(userId);
            log.info("xml import: previous xml-imported data removed (replace=true)");
        }
        XMLInputFactory f = XMLInputFactory.newInstance();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        f.setProperty(XMLInputFactory.IS_COALESCING, false);

        long t0 = System.currentTimeMillis();
        int samples = 0, workouts = 0, sleepRecords = 0, skipped = 0;
        long records = 0;
        Set<LocalDate> days = new TreeSet<>();
        Map<String, Integer> perMetric = new LinkedHashMap<>();

        // pending raw_samples batch: [userId, metric, ts, val, vMin, vMax, unit, source, test]
        List<Object[]> batch = new ArrayList<>(BATCH_SIZE);

        // sleep aggregation: night -> [inBed, awake, core, deep, rem, asleepUnspec, startMinEpoch, endMaxEpoch]
        Map<LocalDate, double[]> sleepAgg = new TreeMap<>();

        try (InputStream bin = new BufferedInputStream(in, 1 << 16)) {
            XMLStreamReader r = f.createXMLStreamReader(bin);
            while (r.hasNext()) {
                int ev = r.next();
                if (ev != XMLStreamConstants.START_ELEMENT) continue;
                String tag = r.getLocalName();
                if ("Record".equals(tag)) {
                    records++;
                    String type = attr(r, "type");
                    if (type == null) { skipped++; continue; }

                    if (SLEEP_TYPE.equals(type)) {
                        LocalDateTime s = IngestService.parseDateTime(attr(r, "startDate"));
                        LocalDateTime e = IngestService.parseDateTime(attr(r, "endDate"));
                        String val = attr(r, "value");
                        if (s == null || e == null || val == null) { skipped++; continue; }
                        double mins = java.time.Duration.between(s, e).toMinutes();
                        if (mins <= 0) continue;
                        LocalDate night = e.toLocalDate();
                        double[] acc = sleepAgg.computeIfAbsent(night, k -> new double[]{0, 0, 0, 0, 0, 0, Double.MAX_VALUE, -Double.MAX_VALUE});
                        String v = val.toLowerCase();
                        if (v.contains("awake")) acc[1] += mins;
                        else if (v.contains("inbed") || v.contains("in_bed")) acc[0] += mins;
                        else if (v.contains("deep")) acc[3] += mins;
                        else if (v.contains("rem")) acc[4] += mins;
                        else if (v.contains("core")) acc[2] += mins;
                        else if (v.contains("asleep")) acc[5] += mins; // AsleepUnspecified / Asleep
                        else { skipped++; continue; }
                        double sd = s.toLocalDate().toEpochDay() + s.toLocalTime().toSecondOfDay() / 86400.0;
                        double ed = e.toLocalDate().toEpochDay() + e.toLocalTime().toSecondOfDay() / 86400.0;
                        acc[6] = Math.min(acc[6], sd);
                        acc[7] = Math.max(acc[7], ed);
                        sleepRecords++;
                        continue;
                    }

                    String metric = HK_MAP.get(type);
                    String value = attr(r, "value");
                    if (metric == null || value == null) {
                        skipped++;
                        continue;
                    }
                    double v;
                    try {
                        v = Double.parseDouble(value.trim());
                    } catch (Exception ex) {
                        skipped++;
                        continue;
                    }
                    LocalDateTime ts = IngestService.parseDateTime(attr(r, "startDate"));
                    if (ts == null) {
                        skipped++;
                        continue;
                    }
                    String unit = attr(r, "unit");
                    double[] norm = IngestService.normalize(metric, v, unit);
                    // cumulative metrics: tag the device family so a day's iPhone total and Watch total are
                    // summed separately and then merged with MAX (never double counted)
                    String src = "xml";
                    if (com.appwatchdoctor.domain.MetricCatalog.isCumulative(metric)) {
                        String sn = attr(r, "sourceName");
                        src = (sn != null && sn.toLowerCase().contains("watch")) ? "xml:watch" : "xml:other";
                    }
                    batch.add(new Object[]{userId, metric, java.sql.Timestamp.valueOf(ts), norm[0], null, null,
                            IngestService.canonicalUnit(metric, unit), src, false});
                    samples++;
                    perMetric.merge(metric, 1, Integer::sum);
                    days.add(ts.toLocalDate());
                    if (batch.size() >= BATCH_SIZE) {
                        db.upsertSamplesBatch(batch);
                        batch.clear();
                    }
                    if (records % 200000 == 0) {
                        log.info("xml import progress: {} records parsed, {} samples queued/inserted ({}s)", records, samples, (System.currentTimeMillis() - t0) / 1000);
                    }
                } else if ("Workout".equals(tag)) {
                    records++;
                    String wt = attr(r, "workoutActivityType");
                    String name = wt == null ? "Workout" : wt.replace("HKWorkoutActivityType", "");
                    LocalDateTime start = IngestService.parseDateTime(attr(r, "startDate"));
                    LocalDateTime end = IngestService.parseDateTime(attr(r, "endDate"));
                    if (start == null) continue;
                    Double dur = parseD(attr(r, "duration"));
                    String durUnit = attr(r, "durationUnit");
                    Double durS = dur;
                    if (dur != null && durUnit != null) {
                        durS = switch (durUnit) {
                            case "min" -> dur * 60;
                            case "hr" -> dur * 3600;
                            default -> dur;
                        };
                    }
                    Double dist = parseD(attr(r, "totalDistance"));
                    String distUnit = attr(r, "totalDistanceUnit");
                    if (dist != null && distUnit != null && distUnit.equalsIgnoreCase("mi")) dist = dist * 1.609344;
                    Double energy = parseD(attr(r, "totalEnergyBurned"));
                    String id = "xml-" + start + "-" + name;
                    db.upsertWorkout(userId, id, name, start, end, durS, dist, energy, null, null, null, null, false);
                    workouts++;
                    days.add(start.toLocalDate());
                }
            }
            r.close();
        }
        // flush remaining samples
        if (!batch.isEmpty()) {
            db.upsertSamplesBatch(batch);
            batch.clear();
        }

        // write aggregated sleep sessions
        int sleepSessions = 0;
        for (var en : sleepAgg.entrySet()) {
            double[] acc = en.getValue();
            double core = acc[2] + acc[5];
            double asleep = core + acc[3] + acc[4];
            // ignore fragments / naps / "in bed only" nights that would poison the sleep baseline
            if (asleep < 90) continue;
            LocalDateTime start = acc[6] < Double.MAX_VALUE
                    ? LocalDate.ofEpochDay((long) Math.floor(acc[6])).atTime(java.time.LocalTime.ofSecondOfDay(Math.round((acc[6] - Math.floor(acc[6])) * 86400) % 86400)) : null;
            LocalDateTime end = acc[7] > -Double.MAX_VALUE
                    ? LocalDate.ofEpochDay((long) Math.floor(acc[7])).atTime(java.time.LocalTime.ofSecondOfDay(Math.round((acc[7] - Math.floor(acc[7])) * 86400) % 86400)) : null;
            db.upsertSleep(userId, en.getKey(), start, end,
                    acc[0] > 0 ? acc[0] : null, asleep > 0 ? asleep : null,
                    acc[4] > 0 ? acc[4] : null, acc[3] > 0 ? acc[3] : null, core > 0 ? core : null,
                    acc[1] > 0 ? acc[1] : null, "xml", false);
            sleepSessions++;
            days.add(en.getKey());
        }

        long parseMs = System.currentTimeMillis() - t0;
        log.info("xml import: {} records, {} samples, {} sleep nights, {} workouts, {} skipped in {}s; evaluating rules ...",
                records, samples, sleepSessions, workouts, skipped, parseMs / 1000);

        // evaluate rules for touched days, only the latest 120 days to keep it bounded
        LocalDate cutoff = LocalDate.now().minusDays(120);
        int evaluated = 0;
        for (LocalDate d : days) {
            if (d.isBefore(cutoff)) continue;
            try {
                ruleEngine.evaluate(userId, d, false, false);
                evaluated++;
            } catch (Exception e) {
                log.warn("rule evaluation failed for {}: {}", d, e.getMessage());
            }
        }
        long totalSec = (System.currentTimeMillis() - t0) / 1000;
        log.info("xml import done in {}s: {} samples, {} sleep nights, {} workouts, rules evaluated for {} days", totalSec, samples, sleepSessions, workouts, evaluated);
        db.insertIngestLog(userId, "xml", samples, workouts, sleepSessions, 0, "ok", "export.xml import, " + records + " records, " + totalSec + "s");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("samples", samples);
        out.put("workouts", workouts);
        out.put("sleep", sleepSessions);
        out.put("skipped", skipped);
        out.put("records", records);
        out.put("daysEvaluated", evaluated);
        out.put("seconds", totalSec);
        out.put("perMetric", perMetric);
        return out;
    }

    private static String attr(XMLStreamReader r, String name) {
        return r.getAttributeValue(null, name);
    }

    private static Double parseD(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return Double.parseDouble(s.trim());
        } catch (Exception e) {
            return null;
        }
    }
}
