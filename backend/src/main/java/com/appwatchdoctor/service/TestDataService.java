package com.appwatchdoctor.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.appwatchdoctor.repo.Db;

/**
 * Generates ~90 days of realistic demo data for a 28-year-old male (175 cm, ~72-74 kg) wearing an
 * Apple Watch Series 7. Everything is flagged test=TRUE so it can be purged with one click.
 */
@Service
public class TestDataService {

    private static final Logger log = LoggerFactory.getLogger(TestDataService.class);

    private final Db db;
    private final RuleEngine ruleEngine;
    private final ReportService reportService;

    public TestDataService(Db db, RuleEngine ruleEngine, ReportService reportService) {
        this.db = db;
        this.ruleEngine = ruleEngine;
        this.reportService = reportService;
    }

    public Map<String, Object> purge(long userId) {
        db.purgeAllTestData(userId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("message", "测试数据已清除");
        return out;
    }

    public Map<String, Object> seed(long userId, int days) {
        int n = Math.max(30, Math.min(365, days));
        db.purgeAllTestData(userId);

        LocalDate today = LocalDate.now();
        Random rnd = new Random(20261228L);
        int samples = 0, workouts = 0, nights = 0;

        for (int i = 0; i < n; i++) {
            LocalDate day = today.minusDays(n - 1 - i);
            double progress = i / (double) (n - 1);
            boolean spikeDay = i >= n - 2;                 // last two days: elevated RHR + low HRV
            boolean spo2DipDay = day.equals(today.minusDays(2));
            boolean shortSleepNight = day.equals(today.minusDays(4));
            boolean heavyWeek = i >= n - 7;

            // resting heart rate
            double rhr = 57 + 1.8 * Math.sin(i / 7.0) + rnd.nextGaussian() * 1.4 + (spikeDay ? 8.5 : 0);
            db.upsertSample(userId, "resting_heart_rate", day.atTime(7, 0), rhr, null, null, "bpm", "hae", true);
            samples++;

            // HRV
            double hrv = 48 + 0.6 * Math.sin(i / 5.0) + rnd.nextGaussian() * 4.5 + (spikeDay ? -17 : 0);
            db.upsertSample(userId, "hrv_sdnn", day.atTime(6, 50), Math.max(12, hrv), null, null, "ms", "hae", true);
            samples++;

            // heart rate, hourly
            for (int h = 0; h < 24; h++) {
                double base = 56 + (h >= 7 && h <= 22 ? 9 : 0);
                double circ = 0;
                if (h == 8 || h == 18) circ = 14;
                if (h == 13) circ = 6;
                double v = base + circ + rnd.nextGaussian() * 3.5;
                db.upsertSample(userId, "heart_rate", day.atTime(h, 15), v, null, null, "bpm", "hae", true);
                samples++;
            }

            // SpO2 during sleep (4 readings)
            for (int k = 0; k < 4; k++) {
                double v = Math.max(93.5, Math.min(99.5, 96.8 + rnd.nextGaussian() * 0.9));
                if (spo2DipDay && k == 2) v = 88.6;
                db.upsertSample(userId, "oxygen_saturation", day.atTime(1 + k, 20), v, null, null, "%", "hae", true);
                samples++;
            }

            // respiratory rate during sleep
            double rr = 14.5 + rnd.nextGaussian() * 0.45;
            db.upsertSample(userId, "respiratory_rate", day.atTime(3, 0), rr, null, null, "次/分", "hae", true);
            samples++;

            // VO2max every 3rd day
            if (i % 3 == 0) {
                double vo2 = 42.6 + 1.7 * progress + rnd.nextGaussian() * 0.35;
                db.upsertSample(userId, "vo2_max", day.atTime(18, 40), vo2, null, null, "mL/kg/min", "hae", true);
                samples++;
            }

            // activity
            double steps = Math.max(2500, Math.min(16000, 8200 + rnd.nextGaussian() * 1900));
            db.upsertSample(userId, "step_count", day.atTime(23, 50), steps, null, null, "步", "hae", true);
            double energy = heavyWeek ? 930 + rnd.nextGaussian() * 60 : 560 + rnd.nextGaussian() * 90;
            db.upsertSample(userId, "active_energy", day.atTime(23, 50), Math.max(200, energy), null, null, "kcal", "hae", true);
            db.upsertSample(userId, "exercise_minutes", day.atTime(23, 50), Math.max(5, 28 + rnd.nextGaussian() * 8), null, null, "分钟", "hae", true);
            db.upsertSample(userId, "distance_km", day.atTime(23, 50), Math.max(1.5, 5.4 + rnd.nextGaussian() * 1.0), null, null, "km", "hae", true);
            samples += 4;

            // sleep (night ending on this day)
            double asleep = shortSleepNight ? 332 : Math.max(360, 435 + rnd.nextGaussian() * 32);
            double deep = asleep * 0.19, rem = asleep * 0.22, core = asleep - deep - rem;
            double inBed = asleep + 28;
            LocalDateTime sleepStart = day.minusDays(1).atTime(23, 5).plusMinutes((long) (rnd.nextGaussian() * 25));
            LocalDateTime sleepEnd = sleepStart.plusMinutes((long) inBed);
            db.upsertSleep(userId, day, sleepStart, sleepEnd, inBed, asleep, rem, deep, core, 28.0, "hae", true);
            nights++;

            // workouts: running every 3rd day, strength every 4th day
            if (i % 3 == 1) {
                LocalDateTime st = day.atTime(18, 30);
                double dur = 2520 + rnd.nextGaussian() * 240; // ~42 min
                LocalDateTime en = st.plusSeconds((long) dur);
                db.upsertWorkout(userId, "test-run-" + day, "Running", st, en, dur, 5.2 + rnd.nextGaussian() * 0.4,
                        420 + rnd.nextGaussian() * 40, 148 + rnd.nextGaussian() * 5, 171 + rnd.nextGaussian() * 4, 112 + rnd.nextGaussian() * 4, "Outdoor", true);
                workouts++;
            }
            if (i % 4 == 2) {
                LocalDateTime st = day.atTime(19, 40);
                double dur = 2400 + rnd.nextGaussian() * 200;
                LocalDateTime en = st.plusSeconds((long) dur);
                db.upsertWorkout(userId, "test-strength-" + day, "Traditional Strength Training", st, en, dur, null,
                        220 + rnd.nextGaussian() * 25, 108 + rnd.nextGaussian() * 4, 142 + rnd.nextGaussian() * 5, 78 + rnd.nextGaussian() * 5, "Indoor", true);
                workouts++;
            }

            // weight every 3rd day (plus today), body fat every 14 days
            if (i % 3 == 0 || i == n - 1) {
                double w = 74.6 - 2.55 * progress + rnd.nextGaussian() * 0.22;
                db.upsertSample(userId, "weight_kg", day.atTime(7, 10), w, null, null, "kg", "manual", true);
                samples++;
            }
            if (i % 14 == 3 || i == n - 1) {
                double bf = 19.4 - 1.2 * progress + rnd.nextGaussian() * 0.12;
                db.upsertSample(userId, "body_fat_pct", day.atTime(7, 12), bf, null, null, "%", "manual", true);
                samples++;
            }
        }

        // ECG records: one AFib (red flag) 10 days ago, two normal
        db.upsertEcg(userId, today.minusDays(10).atTime(21, 12), "Atrial Fibrillation", 96.0, 30.0, null, "hae", true);
        db.upsertEcg(userId, today.minusDays(30).atTime(8, 5), "Sinus Rhythm", 61.0, 30.0, null, "hae", true);
        db.upsertEcg(userId, today.minusDays(45).atTime(8, 2), "Sinus Rhythm", 63.0, 30.0, null, "hae", true);

        // goals (only when the user has none yet)
        if (db.goals(userId).isEmpty()) {
            db.insertGoal(userId, "weight_kg", 74.6, 69.0, today.minusDays(n - 1), today.plusDays(75), "减脂目标：3 个月内到 69 kg");
            db.insertGoal(userId, "body_fat_pct", 19.4, 16.5, today.minusDays(n - 1), today.plusDays(120), "体脂率目标");
        }

        // rules for every day (no pushes for historical test data)
        for (int i = 0; i < n; i++) {
            LocalDate day = today.minusDays(n - 1 - i);
            ruleEngine.evaluate(userId, day, true, false);
        }

        // demo reports: today's daily + last 7 days weekly
        Map<String, Object> daily = reportService.generate(userId, "daily", today, today, true);
        Map<String, Object> weekly = reportService.generate(userId, "weekly", today.minusDays(6), today, true);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("days", n);
        out.put("samples", samples);
        out.put("nights", nights);
        out.put("workouts", workouts);
        out.put("dailyReportGeneratedBy", daily.get("GENERATED_BY"));
        out.put("weeklyReportGeneratedBy", weekly.get("GENERATED_BY"));
        log.info("seeded {} days of test data for user {}", n, userId);
        return out;
    }

    /** list of sample/metric counts so the UI can show what the test dataset contains */
    public Map<String, Object> stats(long userId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalSamples", db.countSamples(userId));
        out.put("metrics", db.distinctMetrics(userId));
        return out;
    }

    public List<String> distinctMetrics(long userId) {
        return db.distinctMetrics(userId);
    }
}
