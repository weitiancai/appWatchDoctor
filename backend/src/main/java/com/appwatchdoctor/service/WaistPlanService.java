package com.appwatchdoctor.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.appwatchdoctor.config.JwtService;
import com.appwatchdoctor.domain.MetricCatalog;
import com.appwatchdoctor.domain.Settings;
import com.appwatchdoctor.repo.Db;

/**
 * "瘦腰/腹肌" 计划：每日时刻表 + 7 天训练轮换 + 打卡 + 腰围记录 + 计划相关的 Bark 推送。
 * 任务定义是写死的（每天 9~10 项习惯 + 3~5 项训练动作），完成记录落在 task_completions 表。
 */
@Service
public class WaistPlanService {

    private static final Logger log = LoggerFactory.getLogger(WaistPlanService.class);
    public static final int TOTAL_DAYS = 84; // 12 weeks

    public record PlanTask(String key, String time, String title, String detail, String category) {}
    public record WorkoutItem(String key, String name, String prescription, String tip, String image) {}
    public record WorkoutDay(String title, String summary, List<WorkoutItem> items) {}

    // ---------------- 每日时刻表 ----------------
    public static final List<PlanTask> TIMETABLE = List.of(
            new PlanTask("t_wake", "07:00", "起床 · 温水 · 空腹称重", "喝 300–500ml 温水；上完厕所空腹称重并记录（至少每周 3 次）", "habit"),
            new PlanTask("t_breakfast", "07:30", "早餐：蛋白 25–30g + 慢碳", "2 个蛋 + 无糖豆浆/牛奶 + 燕麦或全麦；避免油条、甜面包、含糖饮料", "diet"),
            new PlanTask("t_am_move", "上午", "每坐 1 小时起身 2–3 分钟", "接水、走动、靠墙站或做 10 次深蹲；久坐会让腰围和腰背问题更糟", "habit"),
            new PlanTask("t_lunch", "12:00", "午餐：先菜 → 再肉 → 后主食", "1 掌蛋白（约 25–30g）+ 2 拳蔬菜 + 1 拳主食，7–8 分饱", "diet"),
            new PlanTask("t_after_lunch", "12:40", "饭后散步 10–15 分钟", "降低餐后血糖与脂肪堆积，比饭后立刻坐下刷手机强很多", "move"),
            new PlanTask("t_snack", "15:30", "加餐（可选）：无糖酸奶 / 一小把坚果 / 1 个水果", "饿了再吃，不饿可跳过；下午别碰奶茶、蛋糕、薯片", "diet"),
            new PlanTask("t_dinner", "19:00", "晚餐：蛋白足量 + 大量蔬菜，主食减半", "鱼/鸡胸/豆腐 + 蔬菜；20:00 前吃完；不喝酒或尽量少喝", "diet"),
            new PlanTask("t_water", "全天", "喝水 1.5–2 L，不喝含糖饮料", "白水、无糖茶、黑咖啡（下午后少喝）；含糖饮料是腰围的大敌", "habit"),
            new PlanTask("t_relax", "21:30", "睡前放松：拉伸 5 分钟 + 腹式呼吸 2 分钟", "离开屏幕，简单拉伸髋屈肌/腿后侧，呼吸鼻吸 4 秒呼 6 秒", "sleep"),
            new PlanTask("t_sleep", "22:45", "上床，23:00 前睡着，睡够 7–7.5 小时", "睡眠不足会升高食欲激素、让静息心率和 HRV 变差，减脂更慢", "sleep")
    );
    private static final PlanTask WEEKLY_MEASURE = new PlanTask("t_measure", "07:00", "周一量腰围（肚脐水平，呼气末）", "同一时间、同一位置、同一松紧；顺手记录体重", "measure");

    // ---------------- 7 天训练轮换（周一..周日） ----------------
    private static final WorkoutDay[] WORKOUTS = new WorkoutDay[]{
            // 1 Mon
            new WorkoutDay("核心 A + 快走 25 分钟", "约 25–30 分钟，组间休息 45–60 秒；动作慢而稳。每个动作都有示例图",
                    List.of(new WorkoutItem("w1_1", "死虫 Dead Bug", "3×10/侧", "仰卧、腰背贴地，对侧手和脚慢慢伸出再收回，腰不要拱起", "dead_bug"),
                            new WorkoutItem("w1_2", "平板支撑", "3×30–45 秒", "手肘在肩膀正下方，收腹夹臀，身体成一条直线不塌腰", "plank"),
                            new WorkoutItem("w1_3", "臀桥", "3×12", "仰卧屈膝，脚跟发力把屁股往上顶，顶到肩-髋-膝成直线停 1 秒", "glute_bridge"),
                            new WorkoutItem("w1_4", "鸟狗 Bird-dog", "3×10/侧", "四点跪撑，对侧手和腿伸直停 2 秒，骨盆别晃", "bird_dog"),
                            new WorkoutItem("w1_walk", "快走 25 分钟", "中等强度", "能说话但微喘，约 110–130 次/分", "walk"))),
            // 2 Tue
            new WorkoutDay("全身力量 A + 快走 20 分钟", "约 25 分钟，力量为主，休息 60 秒",
                    List.of(new WorkoutItem("w2_1", "徒手深蹲", "3×12", "脚与肩同宽，屁股向后坐、慢下 3 秒，膝盖顺脚尖方向", "squat"),
                            new WorkoutItem("w2_2", "俯卧撑 / 跪姿俯卧撑", "3×8–12", "身体一条直线，下到胸口接近地面再推起；做不了就跪着做", "pushup"),
                            new WorkoutItem("w2_3", "弹力带 / 哑铃划船", "3×12/侧", "身体前倾、背挺直，把弹力带/哑铃拉向髋侧，肩胛骨向脊柱夹", "row"),
                            new WorkoutItem("w2_4", "臀桥", "3×12", "顶峰停 1 秒", "glute_bridge"),
                            new WorkoutItem("w2_walk", "快走 20 分钟", "中等强度", "饭后或下班均可", "walk"))),
            // 3 Wed
            new WorkoutDay("主动恢复：快走/骑车 + 拉伸", "低强度恢复日，感觉轻松",
                    List.of(new WorkoutItem("w3_1", "快走或骑车 35–40 分钟", "低强度", "能轻松说话，微微出汗即可", "walk_bike"),
                            new WorkoutItem("w3_2", "全身拉伸 8 分钟", "髋屈肌 / 腿后侧 / 胸椎 / 小腿", "每个动作停 20–30 秒，不弹震", "stretch"))),
            // 4 Thu
            new WorkoutDay("核心 B + 快走 25 分钟", "约 25–30 分钟，腹部为主但不做颈部代偿",
                    List.of(new WorkoutItem("w4_1", "侧平板", "3×20–30 秒/侧", "侧躺用小臂撑地，身体一条直线，髋别下沉", "side_plank"),
                            new WorkoutItem("w4_2", "卷腹", "3×12", "仰卧屈膝，下巴离胸一拳，用腹部把肩胛卷起来，别用手拉脖子", "crunch"),
                            new WorkoutItem("w4_3", "仰卧屈膝抬腿", "3×10–12", "仰卧屈膝 90°，慢慢放下再抬起；腰一离地就只做半程", "leg_raise"),
                            new WorkoutItem("w4_4", "鸟狗", "3×10/侧", "慢，停 2 秒", "bird_dog"),
                            new WorkoutItem("w4_walk", "快走 25 分钟", "中等强度", "微喘能说话", "walk"))),
            // 5 Fri
            new WorkoutDay("全身力量 B + 快走 20 分钟", "约 25 分钟，单腿与拉力",
                    List.of(new WorkoutItem("w5_1", "分腿蹲", "3×10/侧", "前后脚分开站，上身直立，下蹲到前腿大腿接近水平", "split_squat"),
                            new WorkoutItem("w5_2", "弹力带 / 哑铃划船", "3×12/侧", "沉肩，拉向髋侧", "row"),
                            new WorkoutItem("w5_3", "单腿臀桥", "3×8–10/侧", "一脚踩地另一腿伸直抬起，屁股发力顶起，骨盆保持水平", "single_leg_bridge"),
                            new WorkoutItem("w5_4", "平板支撑", "3×30 秒", "收腹，不塌腰", "plank"),
                            new WorkoutItem("w5_walk", "快走 20 分钟", "中等强度", "可与家人同行", "walk"))),
            // 6 Sat
            new WorkoutDay("长有氧 + 核心 10 分钟", "周末有时间，走久一点",
                    List.of(new WorkoutItem("w6_1", "快走 / 慢跑 40–50 分钟", "中等强度", "能说话但微喘；心率 110–140 次/分", "walk_run"),
                            new WorkoutItem("w6_2", "死虫", "2×10/侧", "慢，腰贴地", "dead_bug"),
                            new WorkoutItem("w6_3", "侧平板", "2×20 秒/侧", "呼吸别憋气", "side_plank"))),
            // 7 Sun
            new WorkoutDay("休息恢复：散步 + 拉伸 + 备餐", "让身体恢复，顺便给下周做准备",
                    List.of(new WorkoutItem("w7_1", "散步 20–30 分钟", "轻松", "完全放松地走", "stroll"),
                            new WorkoutItem("w7_2", "拉伸 10 分钟", "全身", "重点髋屈肌、腿后侧、胸", "stretch"),
                            new WorkoutItem("w7_3", "备餐 & 计划下周", "试做 1–2 顿健康餐，检查下周日程", "把鸡蛋、蔬菜、鸡胸/豆腐备好", "meal_prep")))
    };

    public static final List<String> TIPS = List.of(
            "腰围怎么量：早晨空腹、自然呼气末、肚脐水平绕一圈，软尺贴皮不勒紧；每周一固定时间量一次（同一位置、同一松紧）。",
            "牛仔裤顶肚脐：先换宽松/弹力腰头或大一码，避免纽扣正好压在肚脐上，久坐每 45 分钟起身活动；如果肚脐周围摸到鼓包（咳嗽、用力时变大）、持续疼痛或红肿发热，请到普外科排查脐疝。",
            "腹肌的真相：练腹不能『局部减腰围脂肪』，腹肌是靠体脂下降露出来的（男性约 15% 开始隐约可见，12% 左右清晰）；核心训练让腹肌更紧实、保护腰椎。",
            "热量与蛋白：按 72kg / 175cm / 28 岁 + 每天快走估算，TDEE 约 2400 kcal；建议每天 1900–2100 kcal（缺口 300–400），蛋白 115–145g/天（1.6–2.0 g/kg），每周掉秤 0.3–0.5 kg。",
            "腰围预期：每天坚持走路 + 力量 + 缺口，多数人每周腰围降 0.5–0.8 cm；33 码回到 30 码大约对应腰围降到 80–82cm，12 周是合理起点。",
            "训练不求多：每天 15–25 分钟，能做满 12 周比一次练猛更重要；组间休息 45–60 秒，动作慢而稳，宁少勿伤。",
            "只有「今日训练」需要打卡：每个动作点一下就算完成，动作旁有示例图；时刻表和饮食安排只是建议，不用打卡，做不到也不用焦虑。"
    );

    public static final List<String> PLAN_WEEKS = List.of(
            "第 1–2 周：学动作、轻强度，重点是把 9–10 个日常习惯变成固定节奏",
            "第 3–4 周：每组 +1 次 或 平板 +5 秒；快走时长 +5 分钟",
            "第 5–8 周：增加弹力带/哑铃负重；周六长有氧逐步到 45–50 分钟",
            "第 9–12 周：维持训练与饮食，每 2 周对比腰围/体重趋势决定是否微调热量"
    );

    private final Db db;
    private final GoalService goalService;
    private final PushService pushService;
    private final JwtService jwtService;

    public WaistPlanService(Db db, GoalService goalService, PushService pushService, JwtService jwtService) {
        this.db = db;
        this.goalService = goalService;
        this.pushService = pushService;
        this.jwtService = jwtService;
    }

    // ------------------------------------------------------------------ token & url

    public String tokenFor(long userId, LocalDate date) {
        return jwtService.planToken(userId, date);
    }

    /** @return [userId, epochDay] or null */
    public long[] verify(String token) {
        return jwtService.verifyPlanToken(token);
    }

    public String planUrl(long userId, LocalDate date) {
        Settings s = db.loadSettings(userId);
        String base = s.push != null && s.push.clickUrl != null && !s.push.clickUrl.isBlank() ? s.push.clickUrl.trim() : "http://localhost:18080/";
        int hash = base.indexOf('#');
        if (hash >= 0) base = base.substring(0, hash);
        if (!base.endsWith("/")) base += "/";
        return base + "#/plan?k=" + tokenFor(userId, date);
    }

    // ------------------------------------------------------------------ plan

    private LocalDate planStart(long userId, Settings s) {
        LocalDate start = null;
        if (s.planStartDate != null && !s.planStartDate.isBlank()) {
            try { start = LocalDate.parse(s.planStartDate.trim()); } catch (Exception ignore) {}
        }
        if (start == null) {
            start = LocalDate.now();
            s.planStartDate = start.toString();
            db.saveSettings(userId, s);
        }
        return start;
    }

    private LocalDate tokenDateOrToday(long[] tok) {
        LocalDate d = LocalDate.ofEpochDay(tok[1]);
        return d;
    }

    /** Public-facing plan payload for a user (date is always "today" on the server). */
    public Map<String, Object> buildPlan(long userId, LocalDate date) {
        Settings s = db.loadSettings(userId);
        LocalDate start = planStart(userId, s);
        long dayIndex = Math.max(1, date.toEpochDay() - start.toEpochDay() + 1);
        int weekday = date.getDayOfWeek().getValue(); // 1=Mon..7=Sun
        Set<String> done = db.taskKeysDone(userId, date);

        // timetable & meals are suggestions only (never checkable)
        List<Map<String, Object>> timetable = new ArrayList<>();
        for (PlanTask t : TIMETABLE) timetable.add(taskView(t));
        if (weekday == 1) timetable.add(taskView(WEEKLY_MEASURE));
        timetable.sort((a, b) -> String.valueOf(a.get("time")).compareTo(String.valueOf(b.get("time"))));

        // only the workout items are checkable
        WorkoutDay wd = WORKOUTS[weekday - 1];
        List<Map<String, Object>> workout = new ArrayList<>();
        int doneCount = 0, totalCount = 0;
        for (WorkoutItem it : wd.items()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", it.key());
            m.put("name", it.name());
            m.put("prescription", it.prescription());
            m.put("tip", it.tip());
            m.put("image", it.image());
            m.put("done", done.contains(it.key()));
            workout.add(m);
            totalCount++;
            if (done.contains(it.key())) doneCount++;
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", date.toString());
        out.put("weekday", weekdayLabel(weekday));
        out.put("dayIndex", dayIndex);
        out.put("totalDays", TOTAL_DAYS);
        out.put("weekIndex", (dayIndex - 1) / 7 + 1);
        out.put("planStart", start.toString());
        out.put("timetable", timetable);
        out.put("workoutTitle", wd.title());
        out.put("workoutSummary", wd.summary());
        out.put("workout", workout);
        out.put("progress", Map.of("done", doneCount, "total", totalCount, "pct", totalCount == 0 ? 0 : Math.round(doneCount * 100.0 / totalCount)));
        out.put("waist", waistView(userId));
        out.put("stats", stats(userId, date));
        out.put("tips", TIPS);
        out.put("planWeeks", PLAN_WEEKS);
        out.put("planStartTip", "计划共 12 周（84 天），今天是第 " + dayIndex + " 天");
        return out;
    }

    /** suggestion-only row (no done state / not checkable) */
    private static Map<String, Object> taskView(PlanTask t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", t.key());
        m.put("time", t.time());
        m.put("title", t.title());
        m.put("detail", t.detail());
        m.put("category", t.category());
        m.put("checkable", false);
        return m;
    }

    private static String weekdayLabel(int w) {
        return switch (w) {
            case 1 -> "周一"; case 2 -> "周二"; case 3 -> "周三"; case 4 -> "周四";
            case 5 -> "周五"; case 6 -> "周六"; default -> "周日";
        };
    }

    /** only workout items can be checked; timetable / meals are suggestions and rejected here */
    public boolean isValidTaskKey(LocalDate date, String key) {
        if (key == null || key.isBlank()) return false;
        int weekday = date.getDayOfWeek().getValue();
        for (WorkoutItem it : WORKOUTS[weekday - 1].items()) if (it.key().equals(key)) return true;
        return false;
    }

    /** Toggle/complete a task; returns the updated progress block. */
    public Map<String, Object> completeTask(long userId, LocalDate date, String taskKey, boolean done) {
        if (!isValidTaskKey(date, taskKey)) throw new IllegalArgumentException("只有今日训练项目可以打卡（时刻表与饮食只是建议）");
        db.setTaskDone(userId, date, taskKey, done);
        // recompute progress from a fresh build (cheap enough)
        Map<String, Object> plan = buildPlan(userId, date);
        @SuppressWarnings("unchecked") Map<String, Object> progress = (Map<String, Object>) plan.get("progress");
        return progress;
    }

    private Map<String, Object> stats(long userId, LocalDate date) {
        LocalDate from = date.minusDays(6);
        Set<LocalDate> days = db.taskDaysBetween(userId, from, date);
        int tasks = db.taskCountBetween(userId, from, date);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("daysCheckedLast7", days.size());
        m.put("tasksCheckedLast7", tasks);
        return m;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> waistView(long userId) {
        Map<String, Object> goalRow = null;
        for (Map<String, Object> g : db.goals(userId)) {
            Object metric = null;
            for (var e : g.entrySet()) if (e.getKey().equalsIgnoreCase("metric")) metric = e.getValue();
            if ("waist_cm".equals(metric)) { goalRow = g; break; }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (goalRow != null) {
            Object idObj = null;
            for (var e : goalRow.entrySet()) if (e.getKey().equalsIgnoreCase("id")) idObj = e.getValue();
            if (idObj instanceof Number num) {
                Map<String, Object> view = goalService.view(userId, num.longValue(), true);
                if (view != null) {
                    Map<String, Object> compact = new LinkedHashMap<>();
                    for (String k : new String[]{"id", "targetValue", "currentValue", "startValue", "targetDate", "progressPct", "daysLeft", "trendPerWeek", "projectedValue", "requiredPerWeek", "safePerWeek", "verdict", "verdictLabel", "message", "advice", "series"}) {
                        if (view.containsKey(k)) compact.put(k, view.get(k));
                    }
                    out.put("goal", compact);
                }
            }
        }
        // latest measured waist (raw samples)
        var latest = db.latestSample(userId, "waist_cm");
        if (latest.isPresent()) {
            Object v = null, ts = null;
            for (var e : latest.get().entrySet()) {
                if (e.getKey().equalsIgnoreCase("val")) v = e.getValue();
                if (e.getKey().equalsIgnoreCase("ts")) ts = e.getValue();
            }
            out.put("latestValue", v == null ? null : ((Number) v).doubleValue());
            out.put("latestAt", ts == null ? null : String.valueOf(ts));
        }
        return out;
    }

    /** Record a waist measurement (cm) for "today" from the public plan page. */
    public Map<String, Object> recordWaist(long userId, LocalDate date, double value) {
        if (value < 50 || value > 200) throw new IllegalArgumentException("腰围数值不合理（50–200 cm）");
        LocalDateTime ts = date.atTime(7, 15);
        db.upsertSample(userId, "waist_cm", ts, value, null, null, "cm", "manual", false);
        return waistView(userId);
    }

    // ------------------------------------------------------------------ pushes

    private static final java.time.format.DateTimeFormatter MD = java.time.format.DateTimeFormatter.ofPattern("MM-dd");

    private String morningBody(long userId, LocalDate date, Map<String, Object> plan) {
        long dayIndex = ((Number) plan.get("dayIndex")).longValue();
        StringBuilder sb = new StringBuilder();
        sb.append("第 ").append(dayIndex).append("/").append(TOTAL_DAYS).append(" 天 · 今日训练：").append(plan.get("workoutTitle")).append("\n");
        sb.append("【训练·需打卡】点开看动作示例图，做一项勾一项\n");
        sb.append("【饮食作息·仅供参考，不用打卡】\n");
        sb.append("· 早餐蛋白 25–30g｜午餐先菜再肉后主食\n");
        sb.append("· 晚餐主食减半、20 点前｜饭后走 10–15 分钟\n");
        sb.append("· 喝水 1.5–2L｜每坐 1 小时起身｜22:45 上床\n");
        sb.append("打开今日训练 →");
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private String workoutBody(Map<String, Object> plan) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.valueOf(plan.get("workoutSummary"))).append("\n");
        List<Map<String, Object>> items = (List<Map<String, Object>>) plan.get("workout");
        for (Map<String, Object> it : items) {
            sb.append("· ").append(it.get("name")).append("  ").append(it.get("prescription")).append("\n");
        }
        sb.append("每个动作点开有示例图，做完勾一下 ✓");
        return sb.toString();
    }

    /** Scheduled / manual morning timetable push. */
    public boolean morningPush(long userId, LocalDate date, boolean force) {
        Map<String, Object> plan = buildPlan(userId, date);
        String title = "🌅 " + date.format(MD) + " " + plan.get("weekday") + " · 今日瘦腰计划";
        String body = morningBody(userId, date, plan);
        String url = planUrl(userId, date);
        if (force) return pushService.pushForce(userId, "plan", title, body, url);
        return pushService.push(userId, "plan", "plan_morning:" + date, title, body, url);
    }

    /** Scheduled / manual workout push. */
    @SuppressWarnings("unchecked")
    public boolean workoutPush(long userId, LocalDate date, boolean force) {
        Map<String, Object> plan = buildPlan(userId, date);
        String title = "🏋️ 今日训练 · " + plan.get("workoutTitle");
        String body = workoutBody(plan);
        String url = planUrl(userId, date);
        if (force) return pushService.pushForce(userId, "plan", title, body, url);
        return pushService.push(userId, "plan", "plan_workout:" + date, title, body, url);
    }
}
