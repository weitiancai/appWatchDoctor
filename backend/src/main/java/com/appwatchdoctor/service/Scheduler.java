package com.appwatchdoctor.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.appwatchdoctor.config.AppProperties;
import com.appwatchdoctor.domain.Settings;
import com.appwatchdoctor.repo.Db;

/** Minute-level dispatcher for the user-configurable daily / weekly / monthly reports. */
@Component
public class Scheduler {

    private static final Logger log = LoggerFactory.getLogger(Scheduler.class);

    private final Db db;
    private final ReportService reportService;
    private final AppProperties props;
    private final WaistPlanService waistPlanService;

    public Scheduler(Db db, ReportService reportService, AppProperties props, WaistPlanService waistPlanService) {
        this.db = db;
        this.reportService = reportService;
        this.props = props;
        this.waistPlanService = waistPlanService;
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 20000)
    public void tick() {
        if (!props.isSchedulerEnabled()) return;
        for (Long userId : db.userIds()) {
            try {
                processUser(userId);
            } catch (Exception e) {
                log.warn("scheduler error for user {}: {}", userId, e.toString());
            }
        }
    }

    private void processUser(long userId) {
        Settings s = db.loadSettings(userId);
        if (s.schedule == null) return;
        ZoneId zone;
        try {
            zone = ZoneId.of(s.timezone == null || s.timezone.isBlank() ? "Asia/Shanghai" : s.timezone);
        } catch (Exception e) {
            zone = ZoneId.of("Asia/Shanghai");
        }
        LocalDateTime now = LocalDateTime.now(zone);
        LocalDate today = now.toLocalDate();
        LocalTime time = now.toLocalTime();

        // ---- daily report for yesterday
        if (s.schedule.dailyEnabled) {
            LocalTime due = parseTime(s.schedule.dailyTime, LocalTime.of(7, 30));
            if (!time.isBefore(due)) {
                LocalDate day = today.minusDays(1);
                if (db.tryAcquireJob(userId, "daily", "daily:" + day)) {
                    log.info("generating daily report for {} (user {})", day, userId);
                    reportService.generateAndPush(userId, "daily", day, day, false, false);
                }
            }
        }

        // ---- weekly report for the last 7 complete days
        if (s.schedule.weeklyEnabled) {
            LocalTime due = parseTime(s.schedule.weeklyTime, LocalTime.of(20, 0));
            int wd = s.schedule.weeklyDay < 1 ? 7 : Math.min(7, s.schedule.weeklyDay);
            if (today.getDayOfWeek().getValue() == wd && !time.isBefore(due)) {
                LocalDate end = today.minusDays(1);
                LocalDate start = end.minusDays(6);
                if (db.tryAcquireJob(userId, "weekly", "weekly:" + end)) {
                    log.info("generating weekly report {}..{} (user {})", start, end, userId);
                    reportService.generateAndPush(userId, "weekly", start, end, false, false);
                }
            }
        }

        // ---- waist plan: morning timetable push & daily workout push
        if (s.schedule.planMorningEnabled) {
            LocalTime due = parseTime(s.schedule.planMorningTime, LocalTime.of(7, 0));
            if (!time.isBefore(due) && db.tryAcquireJob(userId, "plan_morning", "plan_morning:" + today)) {
                log.info("sending waist-plan morning push for {} (user {})", today, userId);
                waistPlanService.morningPush(userId, today, false);
            }
        }
        if (s.schedule.planWorkoutEnabled) {
            LocalTime due = parseTime(s.schedule.planWorkoutTime, LocalTime.of(18, 30));
            if (!time.isBefore(due) && db.tryAcquireJob(userId, "plan_workout", "plan_workout:" + today)) {
                log.info("sending waist-plan workout push for {} (user {})", today, userId);
                waistPlanService.workoutPush(userId, today, false);
            }
        }

        // ---- monthly report for the previous calendar month
        if (s.schedule.monthlyEnabled) {
            LocalTime due = parseTime(s.schedule.monthlyTime, LocalTime.of(9, 0));
            int dom = Math.max(1, Math.min(28, s.schedule.monthlyDay));
            if (today.getDayOfMonth() == dom && !time.isBefore(due)) {
                YearMonth ym = YearMonth.from(today).minusMonths(1);
                LocalDate start = ym.atDay(1);
                LocalDate end = ym.atEndOfMonth();
                if (db.tryAcquireJob(userId, "monthly", "monthly:" + ym)) {
                    log.info("generating monthly report {} (user {})", ym, userId);
                    reportService.generateAndPush(userId, "monthly", start, end, false, false);
                }
            }
        }
    }

    private static LocalTime parseTime(String raw, LocalTime def) {
        if (raw == null || raw.isBlank()) return def;
        try {
            return LocalTime.parse(raw.trim());
        } catch (Exception e) {
            return def;
        }
    }

    @SuppressWarnings("unused")
    private static boolean isWeekend(DayOfWeek d) {
        return d == DayOfWeek.SATURDAY || d == DayOfWeek.SUNDAY;
    }
}
