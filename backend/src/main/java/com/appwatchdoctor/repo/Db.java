package com.appwatchdoctor.repo;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.appwatchdoctor.domain.Settings;
import com.fasterxml.jackson.databind.ObjectMapper;

/** All small data-access helpers. Uses plain JdbcTemplate (no JPA) to stay light on a 1.7 GB server. */
@Repository
public class Db {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper = new ObjectMapper();

    public Db(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public JdbcTemplate jdbc() { return jdbc; }

    // ---------------- users / profile / settings ----------------

    public Optional<Map<String, Object>> findUserByUsername(String username) {
        return jdbc.queryForList("SELECT * FROM users WHERE username = ?", username).stream().findFirst();
    }

    public Optional<Map<String, Object>> findUserById(long id) {
        return jdbc.queryForList("SELECT * FROM users WHERE id = ?", id).stream().findFirst();
    }

    public int countUsers() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class);
        return n == null ? 0 : n;
    }

    public List<Long> userIds() {
        return jdbc.queryForList("SELECT id FROM users ORDER BY id", Long.class);
    }

    public Long firstUserId() {
        List<Long> ids = jdbc.queryForList("SELECT id FROM users ORDER BY id", Long.class);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public long insertUser(String username, String passwordHash) {
        jdbc.update("INSERT INTO users(username, password_hash) VALUES (?, ?)", username, passwordHash);
        return jdbc.queryForObject("SELECT id FROM users WHERE username = ?", Long.class, username);
    }

    public void updatePassword(long userId, String passwordHash) {
        jdbc.update("UPDATE users SET password_hash = ? WHERE id = ?", passwordHash, userId);
    }

    public void upsertProfile(long userId, String displayName, String gender, LocalDate birthDate, Double heightCm) {
        jdbc.update("MERGE INTO profile (user_id, display_name, gender, birth_date, height_cm, updated_at) KEY(user_id) VALUES (?,?,?,?,?,CURRENT_TIMESTAMP)",
                userId, displayName, gender, birthDate == null ? null : java.sql.Date.valueOf(birthDate), heightCm);
    }

    public Map<String, Object> getProfile(long userId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM profile WHERE user_id = ?", userId);
        return rows.isEmpty() ? Map.of() : rows.get(0);
    }

    public Settings loadSettings(long userId) {
        List<String> rows = jdbc.queryForList("SELECT payload FROM user_settings WHERE user_id = ?", String.class, userId);
        if (rows.isEmpty()) return new Settings();
        try {
            return mapper.readValue(rows.get(0), Settings.class);
        } catch (Exception e) {
            return new Settings();
        }
    }

    public void saveSettings(long userId, Settings s) {
        try {
            String json = mapper.writeValueAsString(s);
            jdbc.update("MERGE INTO user_settings (user_id, payload, updated_at) KEY(user_id) VALUES (?,?,CURRENT_TIMESTAMP)", userId, json);
        } catch (Exception e) {
            throw new IllegalStateException("cannot save settings", e);
        }
    }

    // ---------------- raw samples ----------------

    public void upsertSample(long userId, String metric, LocalDateTime ts, Double value, Double vMin, Double vMax,
                             String unit, String source, boolean test) {
        jdbc.update("MERGE INTO raw_samples (user_id, metric, ts, val, v_min, v_max, unit, source, test) KEY(user_id, metric, ts, source) VALUES (?,?,?,?,?,?,?,?,?)",
                userId, metric, Timestamp.valueOf(ts), value, vMin, vMax, unit, source == null ? "hae" : source, test);
    }

    /** Batch upsert (same semantics as {@link #upsertSample}); args = [userId, metric, ts, val, vMin, vMax, unit, source, test]. */
    public void upsertSamplesBatch(List<Object[]> batchArgs) {
        if (batchArgs == null || batchArgs.isEmpty()) return;
        jdbc.batchUpdate("MERGE INTO raw_samples (user_id, metric, ts, val, v_min, v_max, unit, source, test) KEY(user_id, metric, ts, source) VALUES (?,?,?,?,?,?,?,?,?)", batchArgs);
    }

    public List<Map<String, Object>> dailySeries(long userId, String metric, LocalDate from, LocalDate to) {
        Timestamp f = Timestamp.valueOf(from.atStartOfDay());
        Timestamp t = Timestamp.valueOf(to.plusDays(1).atStartOfDay());
        if (com.appwatchdoctor.domain.MetricCatalog.isCumulative(metric)) {
            // cumulative metrics: sum samples per (day, source), then take the max across sources so that
            // the XML raw records and the HAE daily summary (or watch vs iPhone) are never double counted
            return jdbc.queryForList(
                    "SELECT d, MAX(s) AS avg, MIN(s) AS min, MAX(s) AS max, SUM(c) AS cnt FROM (" +
                    "  SELECT CAST(ts AS DATE) AS d, source, SUM(COALESCE(val,0)) AS s, COUNT(*) AS c " +
                    "  FROM raw_samples WHERE user_id=? AND metric=? AND ts >= ? AND ts < ? GROUP BY CAST(ts AS DATE), source" +
                    ") t GROUP BY d ORDER BY d",
                    userId, metric, f, t);
        }
        return jdbc.queryForList(
                "SELECT CAST(ts AS DATE) AS d, AVG(val) AS avg, MIN(COALESCE(v_min, val)) AS min, MAX(COALESCE(v_max, val)) AS max, COUNT(*) AS cnt " +
                "FROM raw_samples WHERE user_id=? AND metric=? AND ts >= ? AND ts < ? GROUP BY CAST(ts AS DATE) ORDER BY d",
                userId, metric, f, t);
    }

    /** Deletes everything imported from Apple's export.xml (samples with source xml / xml:watch / xml:other, xml sleep, xml workouts). */
    public void deleteXmlData(long userId) {
        jdbc.update("DELETE FROM raw_samples WHERE user_id=? AND (source='xml' OR source LIKE 'xml:%')", userId);
        jdbc.update("DELETE FROM sleep_sessions WHERE user_id=? AND source='xml'", userId);
        jdbc.update("DELETE FROM workouts WHERE user_id=? AND external_id LIKE 'xml-%'", userId);
    }

    public int deleteSamplesByMetric(long userId, String metric) {
        return jdbc.update("DELETE FROM raw_samples WHERE user_id=? AND metric=?", userId, metric);
    }

    public List<Map<String, Object>> dailySeriesAll(long userId, String metric, LocalDate from, LocalDate to) {
        return dailySeries(userId, metric, from, to);
    }

    public List<Map<String, Object>> rawRange(long userId, String metric, LocalDateTime from, LocalDateTime to, int limit) {
        if (metric == null || metric.isBlank()) {
            return jdbc.queryForList("SELECT * FROM raw_samples WHERE user_id=? AND ts>=? AND ts<? ORDER BY ts DESC LIMIT ?",
                    userId, Timestamp.valueOf(from), Timestamp.valueOf(to), limit);
        }
        return jdbc.queryForList("SELECT * FROM raw_samples WHERE user_id=? AND metric=? AND ts>=? AND ts<? ORDER BY ts DESC LIMIT ?",
                userId, metric, Timestamp.valueOf(from), Timestamp.valueOf(to), limit);
    }

    public Optional<Map<String, Object>> latestSample(long userId, String metric) {
        return jdbc.queryForList("SELECT * FROM raw_samples WHERE user_id=? AND metric=? ORDER BY ts DESC LIMIT 1", userId, metric)
                .stream().findFirst();
    }

    public List<Map<String, Object>> latestSamplesPerMetric(long userId) {
        return jdbc.queryForList(
                "SELECT r.metric, r.val AS val, r.unit, r.ts, r.source, r.test FROM raw_samples r JOIN " +
                "(SELECT metric, MAX(ts) mts FROM raw_samples WHERE user_id=? GROUP BY metric) m ON r.metric=m.metric AND r.ts=m.mts WHERE r.user_id=?",
                userId, userId);
    }

    public List<String> distinctMetrics(long userId) {
        return jdbc.queryForList("SELECT DISTINCT metric FROM raw_samples WHERE user_id=? ORDER BY metric", String.class, userId);
    }

    public int deleteTestSamples(long userId) {
        return jdbc.update("DELETE FROM raw_samples WHERE user_id=? AND test=TRUE", userId);
    }

    public int deleteSample(long userId, long id) {
        return jdbc.update("DELETE FROM raw_samples WHERE user_id=? AND id=?", userId, id);
    }

    /** removes every row flagged as test data (samples, sleep, workouts, ecg, findings, reports) */
    public void purgeAllTestData(long userId) {
        deleteTestSamples(userId);
        deleteTestSleep(userId);
        deleteTestWorkouts(userId);
        deleteTestEcg(userId);
        deleteTestFindings(userId);
        deleteTestReports(userId);
    }

    public Optional<LocalDateTime> newestSampleTime(long userId) {
        Timestamp t = jdbc.queryForObject("SELECT MAX(ts) FROM raw_samples WHERE user_id=?", Timestamp.class, userId);
        return t == null ? Optional.empty() : Optional.of(t.toLocalDateTime());
    }

    public int countSamples(long userId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM raw_samples WHERE user_id=?", Integer.class, userId);
        return n == null ? 0 : n;
    }

    // ---------------- sleep ----------------

    public void upsertSleep(long userId, LocalDate night, LocalDateTime start, LocalDateTime end, Double inBedMin,
                            Double asleepMin, Double remMin, Double deepMin, Double coreMin, Double awakeMin,
                            String source, boolean test) {
        jdbc.update("MERGE INTO sleep_sessions (user_id, night_date, sleep_start, sleep_end, in_bed_min, asleep_min, rem_min, deep_min, core_min, awake_min, source, test, updated_at) " +
                "KEY(user_id, night_date, source) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)",
                userId, java.sql.Date.valueOf(night),
                start == null ? null : Timestamp.valueOf(start), end == null ? null : Timestamp.valueOf(end),
                inBedMin, asleepMin, remMin, deepMin, coreMin, awakeMin, source == null ? "hae" : source, test);
    }

    public List<Map<String, Object>> sleepRange(long userId, LocalDate from, LocalDate to) {
        return jdbc.queryForList("SELECT * FROM sleep_sessions WHERE user_id=? AND night_date>=? AND night_date<=? ORDER BY night_date",
                userId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
    }

    public int deleteTestSleep(long userId) {
        return jdbc.update("DELETE FROM sleep_sessions WHERE user_id=? AND test=TRUE", userId);
    }

    // ---------------- workouts ----------------

    public void upsertWorkout(long userId, String externalId, String name, LocalDateTime start, LocalDateTime end,
                              Double durationS, Double distanceKm, Double activeEnergy, Double avgHr, Double maxHr,
                              Double minHr, String location, boolean test) {
        jdbc.update("MERGE INTO workouts (user_id, external_id, name, start_ts, end_ts, duration_s, distance_km, active_energy, avg_hr, max_hr, min_hr, location, test) " +
                "KEY(user_id, external_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                userId, externalId, name, start == null ? null : Timestamp.valueOf(start), end == null ? null : Timestamp.valueOf(end),
                durationS, distanceKm, activeEnergy, avgHr, maxHr, minHr, location, test);
    }

    public List<Map<String, Object>> workoutsRange(long userId, LocalDate from, LocalDate to) {
        return jdbc.queryForList("SELECT * FROM workouts WHERE user_id=? AND start_ts >= ? AND start_ts < ? ORDER BY start_ts DESC",
                userId, Timestamp.valueOf(from.atStartOfDay()), Timestamp.valueOf(to.plusDays(1).atStartOfDay()));
    }

    public int deleteTestWorkouts(long userId) {
        return jdbc.update("DELETE FROM workouts WHERE user_id=? AND test=TRUE", userId);
    }

    // ---------------- ecg ----------------

    public void upsertEcg(long userId, LocalDateTime recordedAt, String classification, Double avgHr, Double durationS,
                          String symptoms, String source, boolean test) {
        jdbc.update("MERGE INTO ecg_records (user_id, recorded_at, classification, avg_hr, duration_s, symptoms, source, test) KEY(user_id, recorded_at, classification) VALUES (?,?,?,?,?,?,?,?)",
                userId, Timestamp.valueOf(recordedAt), classification, avgHr, durationS, symptoms, source == null ? "hae" : source, test);
    }

    public List<Map<String, Object>> ecgList(long userId, int limit) {
        return jdbc.queryForList("SELECT * FROM ecg_records WHERE user_id=? ORDER BY recorded_at DESC LIMIT ?", userId, limit);
    }

    public int deleteTestEcg(long userId) {
        return jdbc.update("DELETE FROM ecg_records WHERE user_id=? AND test=TRUE", userId);
    }

    // ---------------- findings ----------------

    public void deleteFindingsForDay(long userId, LocalDate day) {
        jdbc.update("DELETE FROM findings WHERE user_id=? AND finding_date=?", userId, java.sql.Date.valueOf(day));
    }

    public void insertFinding(long userId, LocalDate day, String ruleId, String severity, String metric, String title, String detail, Double z, boolean test) {
        jdbc.update("MERGE INTO findings (user_id, finding_date, rule_id, severity, metric, title, detail, z, test) KEY(user_id, finding_date, rule_id) VALUES (?,?,?,?,?,?,?,?,?)",
                userId, java.sql.Date.valueOf(day), ruleId, severity, metric, title, detail, z, test);
    }

    public List<Map<String, Object>> findingsRange(long userId, LocalDate from, LocalDate to) {
        return jdbc.queryForList("SELECT * FROM findings WHERE user_id=? AND finding_date>=? AND finding_date<=? ORDER BY finding_date DESC, CASE severity WHEN 'red' THEN 0 WHEN 'orange' THEN 1 WHEN 'yellow' THEN 2 ELSE 3 END, id DESC",
                userId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
    }

    public int deleteTestFindings(long userId) {
        return jdbc.update("DELETE FROM findings WHERE user_id=? AND test=TRUE", userId);
    }

    // ---------------- reports ----------------

    public void saveReport(long userId, String kind, LocalDate periodStart, LocalDate periodEnd, String title, String status,
                           String headline, String contentMd, String structuredJson, String model, String generatedBy,
                           int tokensIn, int tokensOut, boolean test) {
        jdbc.update("MERGE INTO reports (user_id, kind, period_start, period_end, title, status, headline, content_md, structured_json, model, generated_by, tokens_in, tokens_out, test, created_at) " +
                "KEY(user_id, kind, period_start) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)",
                userId, kind, java.sql.Date.valueOf(periodStart), java.sql.Date.valueOf(periodEnd), title, status, headline,
                contentMd, structuredJson, model, generatedBy, tokensIn, tokensOut, test);
    }

    public List<Map<String, Object>> reports(long userId, String kind, int limit, boolean withContent) {
        String cols = withContent ? "*" : "id, user_id, kind, period_start, period_end, title, status, headline, model, generated_by, tokens_in, tokens_out, pushed, test, created_at";
        if (kind == null || kind.isBlank()) {
            return jdbc.queryForList("SELECT " + cols + " FROM reports WHERE user_id=? ORDER BY period_start DESC, id DESC LIMIT ?", userId, limit);
        }
        return jdbc.queryForList("SELECT " + cols + " FROM reports WHERE user_id=? AND kind=? ORDER BY period_start DESC, id DESC LIMIT ?", userId, kind, limit);
    }

    public Optional<Map<String, Object>> reportById(long userId, long id) {
        return jdbc.queryForList("SELECT * FROM reports WHERE user_id=? AND id=?", userId, id).stream().findFirst();
    }

    public Optional<Map<String, Object>> reportByKey(long userId, String kind, LocalDate periodStart) {
        return jdbc.queryForList("SELECT * FROM reports WHERE user_id=? AND kind=? AND period_start=?", userId, kind, java.sql.Date.valueOf(periodStart))
                .stream().findFirst();
    }

    public void markReportPushed(long userId, LocalDate periodStart, String kind) {
        jdbc.update("UPDATE reports SET pushed=TRUE WHERE user_id=? AND kind=? AND period_start=?", userId, kind, java.sql.Date.valueOf(periodStart));
    }

    public int deleteTestReports(long userId) {
        return jdbc.update("DELETE FROM reports WHERE user_id=? AND test=TRUE", userId);
    }

    // ---------------- goals ----------------

    public long insertGoal(long userId, String metric, Double startValue, double targetValue, LocalDate startDate, LocalDate targetDate, String note) {
        jdbc.update("INSERT INTO goals (user_id, metric, start_value, target_value, start_date, target_date, note) VALUES (?,?,?,?,?,?,?)",
                userId, metric, startValue, targetValue, java.sql.Date.valueOf(startDate), java.sql.Date.valueOf(targetDate), note);
        return jdbc.queryForObject("SELECT MAX(id) FROM goals WHERE user_id=?", Long.class, userId);
    }

    public List<Map<String, Object>> goals(long userId) {
        return jdbc.queryForList("SELECT * FROM goals WHERE user_id=? ORDER BY (status='active') DESC, target_date ASC", userId);
    }

    public Optional<Map<String, Object>> goal(long userId, long id) {
        return jdbc.queryForList("SELECT * FROM goals WHERE user_id=? AND id=?", userId, id).stream().findFirst();
    }

    public void updateGoal(long userId, long id, String metric, Double startValue, double targetValue, LocalDate startDate, LocalDate targetDate, String note, String status) {
        jdbc.update("UPDATE goals SET metric=?, start_value=?, target_value=?, start_date=?, target_date=?, note=?, status=? WHERE user_id=? AND id=?",
                metric, startValue, targetValue, java.sql.Date.valueOf(startDate), java.sql.Date.valueOf(targetDate), note, status, userId, id);
    }

    public void deleteGoal(long userId, long id) {
        jdbc.update("DELETE FROM goals WHERE user_id=? AND id=?", userId, id);
    }

    // ---------------- alerts / usage / ingest log / job runs ----------------

    /** @return true when the dedupe key was new and the row was inserted */
    public boolean insertAlert(long userId, String kind, String dedupeKey, String title, String body, String status, String error) {
        try {
            jdbc.update("INSERT INTO alerts (user_id, kind, dedupe_key, title, body, status, error) VALUES (?,?,?,?,?,?,?)",
                    userId, kind, dedupeKey, title, body, status, error);
            return true;
        } catch (org.springframework.dao.DuplicateKeyException e) {
            return false;
        }
    }

    public List<Map<String, Object>> alerts(long userId, int limit) {
        return jdbc.queryForList("SELECT * FROM alerts WHERE user_id=? ORDER BY id DESC LIMIT ?", userId, limit);
    }

    public void updateAlertStatus(long userId, String dedupeKey, String status, String error) {
        jdbc.update("UPDATE alerts SET status=?, error=? WHERE user_id=? AND dedupe_key=?", status, error, userId, dedupeKey);
    }

    public void insertUsage(long userId, String purpose, String model, int promptTokens, int completionTokens, long latencyMs, boolean ok, String error) {
        jdbc.update("INSERT INTO llm_usage (user_id, purpose, model, prompt_tokens, completion_tokens, total_tokens, latency_ms, ok, error) VALUES (?,?,?,?,?,?,?,?,?)",
                userId, purpose, model, promptTokens, completionTokens, promptTokens + completionTokens, (int) latencyMs, ok, error);
    }

    public List<Map<String, Object>> usageDaily(long userId, int days) {
        return jdbc.queryForList(
                "SELECT CAST(ts AS DATE) AS d, COUNT(*) AS calls, SUM(prompt_tokens) AS prompt_tokens, SUM(completion_tokens) AS completion_tokens, SUM(total_tokens) AS total_tokens, SUM(CASE WHEN ok THEN 1 ELSE 0 END) AS ok_calls " +
                "FROM llm_usage WHERE user_id=? AND ts >= DATEADD('DAY', ?, CURRENT_DATE) GROUP BY CAST(ts AS DATE) ORDER BY d",
                userId, -days);
    }

    public List<Map<String, Object>> usageByPurpose(long userId) {
        return jdbc.queryForList(
                "SELECT purpose, COUNT(*) AS calls, SUM(prompt_tokens) AS prompt_tokens, SUM(completion_tokens) AS completion_tokens, SUM(total_tokens) AS total_tokens " +
                "FROM llm_usage WHERE user_id=? GROUP BY purpose ORDER BY total_tokens DESC", userId);
    }

    public List<Map<String, Object>> usageByModel(long userId) {
        return jdbc.queryForList(
                "SELECT model, COUNT(*) AS calls, SUM(prompt_tokens) AS prompt_tokens, SUM(completion_tokens) AS completion_tokens, SUM(total_tokens) AS total_tokens " +
                "FROM llm_usage WHERE user_id=? GROUP BY model ORDER BY total_tokens DESC", userId);
    }

    public Map<String, Object> usageTotals(long userId) {
        return jdbc.queryForMap(
                "SELECT COUNT(*) AS calls, COALESCE(SUM(prompt_tokens),0) AS prompt_tokens, COALESCE(SUM(completion_tokens),0) AS completion_tokens, COALESCE(SUM(total_tokens),0) AS total_tokens, COALESCE(SUM(CASE WHEN ok THEN 0 ELSE 1 END),0) AS failed_calls FROM llm_usage WHERE user_id=?",
                userId);
    }

    public void insertIngestLog(long userId, String source, int samples, int workouts, int sleep, int ecg, String status, String message) {
        jdbc.update("INSERT INTO ingest_log (user_id, source, samples, workouts, sleep, ecg, status, message) VALUES (?,?,?,?,?,?,?,?)",
                userId, source, samples, workouts, sleep, ecg, status, message);
    }

    public List<Map<String, Object>> ingestLogs(long userId, int limit) {
        return jdbc.queryForList("SELECT * FROM ingest_log WHERE user_id=? ORDER BY id DESC LIMIT ?", userId, limit);
    }

    // ---------------- ask (问医生) history ----------------

    public void insertAsk(long userId, String question, String answer, String model, int tokens) {
        jdbc.update("INSERT INTO ask_history (user_id, question, answer, model, tokens) VALUES (?,?,?,?,?)",
                userId, question, answer, model, tokens);
    }

    public List<Map<String, Object>> askHistory(long userId, int limit) {
        return jdbc.queryForList("SELECT * FROM ask_history WHERE user_id=? ORDER BY id DESC LIMIT ?", userId, limit);
    }

    public List<Map<String, Object>> askHistoryBetween(long userId, LocalDate from, LocalDate to) {
        return jdbc.queryForList("SELECT * FROM ask_history WHERE user_id=? AND created_at >= ? AND created_at < ? ORDER BY id ASC",
                userId, Timestamp.valueOf(from.atStartOfDay()), Timestamp.valueOf(to.plusDays(1).atStartOfDay()));
    }

    public void deleteAsk(long userId, long id) {
        jdbc.update("DELETE FROM ask_history WHERE user_id=? AND id=?", userId, id);
    }

    // ---------------- waist plan task completions ----------------

    public void setTaskDone(long userId, LocalDate day, String taskKey, boolean done) {
        if (done) {
            jdbc.update("MERGE INTO task_completions (user_id, plan_day, task_key, done_at) KEY(user_id, plan_day, task_key) VALUES (?,?,?,CURRENT_TIMESTAMP)",
                    userId, java.sql.Date.valueOf(day), taskKey);
        } else {
            jdbc.update("DELETE FROM task_completions WHERE user_id=? AND plan_day=? AND task_key=?", userId, java.sql.Date.valueOf(day), taskKey);
        }
    }

    public java.util.Set<String> taskKeysDone(long userId, LocalDate day) {
        return new java.util.HashSet<>(jdbc.queryForList("SELECT task_key FROM task_completions WHERE user_id=? AND plan_day=?", String.class, userId, java.sql.Date.valueOf(day)));
    }

    public java.util.Set<LocalDate> taskDaysBetween(long userId, LocalDate from, LocalDate to) {
        java.util.Set<LocalDate> out = new java.util.HashSet<>();
        for (java.sql.Date d : jdbc.queryForList("SELECT DISTINCT plan_day FROM task_completions WHERE user_id=? AND task_key LIKE 'w%' AND plan_day>=? AND plan_day<=?", java.sql.Date.class, userId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to))) {
            out.add(d.toLocalDate());
        }
        return out;
    }

    public int taskCountBetween(long userId, LocalDate from, LocalDate to) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM task_completions WHERE user_id=? AND task_key LIKE 'w%' AND plan_day>=? AND plan_day<=?", Integer.class, userId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
        return n == null ? 0 : n;
    }

    /** @return true when acquired (first time for this job+key) */
    public boolean tryAcquireJob(long userId, String job, String runKey) {
        try {
            jdbc.update("INSERT INTO job_runs (user_id, job, run_key) VALUES (?,?,?)", userId, job, runKey);
            return true;
        } catch (org.springframework.dao.DuplicateKeyException e) {
            return false;
        }
    }
}
