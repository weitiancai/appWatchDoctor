package com.appwatchdoctor.service;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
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
 * quantity records produced by Apple Watch Series 7. Sleep category records are skipped
 * (use Health Auto Export for sleep).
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
    }

    private final Db db;
    private final RuleEngine ruleEngine;

    public XmlImportService(Db db, RuleEngine ruleEngine) {
        this.db = db;
        this.ruleEngine = ruleEngine;
    }

    public Map<String, Object> importXml(long userId, InputStream in) throws Exception {
        XMLInputFactory f = XMLInputFactory.newInstance();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        f.setProperty(XMLInputFactory.IS_COALESCING, false);

        int samples = 0, workouts = 0, skipped = 0;
        Set<LocalDate> days = new TreeSet<>();
        Map<String, Integer> perMetric = new LinkedHashMap<>();

        try (InputStream bin = new BufferedInputStream(in, 1 << 16)) {
            XMLStreamReader r = f.createXMLStreamReader(bin);
            while (r.hasNext()) {
                int ev = r.next();
                if (ev != XMLStreamConstants.START_ELEMENT) continue;
                String tag = r.getLocalName();
                if ("Record".equals(tag)) {
                    String type = attr(r, "type");
                    String metric = HK_MAP.get(type);
                    String value = attr(r, "value");
                    if (metric == null || value == null) {
                        skipped++;
                        continue;
                    }
                    double v;
                    try {
                        v = Double.parseDouble(value);
                    } catch (Exception e) {
                        skipped++;
                        continue;
                    }
                    String start = attr(r, "startDate");
                    LocalDateTime ts = IngestService.parseDateTime(start);
                    if (ts == null) {
                        skipped++;
                        continue;
                    }
                    String unit = attr(r, "unit");
                    String source = attr(r, "sourceName");
                    if (source == null) source = "xml";
                    String src = source.length() > 60 ? source.substring(0, 60) : source;
                    // "Apple Watch" / "iPhone" both become source tag "xml" so re-import stays idempotent
                    db.upsertSample(userId, metric, ts, v, null, null, unit, "xml", false);
                    samples++;
                    perMetric.merge(metric, 1, Integer::sum);
                    days.add(ts.toLocalDate());
                } else if ("Workout".equals(tag)) {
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
                    String id = "xml-" + (start) + "-" + name;
                    db.upsertWorkout(userId, id, name, start, end, durS, dist, energy, null, null, null, null, false);
                    workouts++;
                    days.add(start.toLocalDate());
                }
            }
            r.close();
        }

        // evaluate rules for touched days, but only the latest 120 days to keep it fast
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

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("samples", samples);
        out.put("workouts", workouts);
        out.put("skipped", skipped);
        out.put("daysEvaluated", evaluated);
        out.put("perMetric", perMetric);
        log.info("xml import done: {} samples, {} workout-ish records, {} skipped", samples, workouts, skipped);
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
