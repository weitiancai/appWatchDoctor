package com.appwatchdoctor.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Catalog of canonical metrics: code, chinese name, unit, grouping, display precision, "better" direction, description. */
public final class MetricCatalog {

    public record MetricDef(String code, String name, String unit, String group, int precision, String better, String desc) {}

    private static final Map<String, MetricDef> DEFS = new LinkedHashMap<>();
    private static final Map<String, String> HAE_NAME_MAP = new LinkedHashMap<>();

    private static void def(String code, String name, String unit, String group, int precision, String better, String desc) {
        DEFS.put(code, new MetricDef(code, name, unit, group, precision, better, desc));
    }

    static {
        // 心血管
        def("heart_rate", "心率", "bpm", "心血管", 0, "neutral", "Apple Watch 光学心率传感器记录的心率，运动时采样更密");
        def("resting_heart_rate", "静息心率", "bpm", "心血管", 0, "lower", "静息状态下的心率，长期升高常见于疲劳、感染、压力或训练过度");
        def("hrv_sdnn", "心率变异性 HRV", "ms", "心血管", 0, "higher", "相邻心跳间隔的标准差（SDNN），反映自主神经恢复状态，单次波动大，看 7 天趋势");
        def("heart_rate_recovery", "1 分钟心率恢复", "bpm", "心血管", 0, "higher", "运动结束后 1 分钟心率下降值，数值越高心肺恢复越好");
        def("walking_heart_rate", "步行平均心率", "bpm", "心血管", 0, "lower", "日常步行时的平均心率");
        def("atrial_fibrillation_burden", "房颤负荷", "%", "心血管", 1, "lower", "过去一段时间处于心房颤动的时间占比（需开启房颤历史）");
        def("systolic", "收缩压", "mmHg", "心血管", 0, "lower", "手动录入的血压高压值");
        def("diastolic", "舒张压", "mmHg", "心血管", 0, "lower", "手动录入的血压低压值");
        // 呼吸
        def("oxygen_saturation", "血氧饱和度", "%", "呼吸", 1, "higher", "夜间及手动测量的血氧，消费级估算，不等于医疗级血氧仪");
        def("respiratory_rate", "呼吸频率", "次/分", "呼吸", 1, "neutral", "睡眠期间推算的每分钟呼吸次数");
        def("breathing_disturbances", "睡眠呼吸紊乱", "次/小时", "呼吸", 1, "lower", "睡眠期间呼吸紊乱次数（需 watchOS 11+ 与支持的机型）");
        // 睡眠
        def("sleep_asleep_min", "睡眠时长", "分钟", "睡眠", 0, "higher", "每晚实际睡着的时间（不含清醒）");
        def("sleep_deep_min", "深睡", "分钟", "睡眠", 0, "higher", "深度睡眠时长");
        def("sleep_rem_min", "快速眼动", "分钟", "睡眠", 0, "neutral", "REM 睡眠时长");
        def("sleep_core_min", "核心睡眠", "分钟", "睡眠", 0, "neutral", "浅睡/核心睡眠时长");
        def("sleep_efficiency", "睡眠效率", "%", "睡眠", 0, "higher", "睡着时间 / 卧床时间");
        def("sleep_start_hour", "入睡时间", "点", "睡眠", 1, "neutral", "入睡时刻（小时，24 小时制）");
        // 体能/活动
        def("vo2_max", "最大摄氧量 VO₂max", "mL/kg/min", "体能", 1, "higher", "心肺适能估算值，户外步行/跑步时更新");
        def("step_count", "步数", "步", "活动", 0, "higher", "每日步数");
        def("active_energy", "活动能量", "kcal", "活动", 0, "higher", "活动消耗的热量");
        def("basal_energy", "基础能量", "kcal", "活动", 0, "neutral", "基础代谢消耗");
        def("exercise_minutes", "锻炼分钟", "分钟", "活动", 0, "higher", "Apple Watch 认定的锻炼分钟数");
        def("distance_km", "步行/跑步距离", "km", "活动", 2, "higher", "步行与跑步累计距离");
        def("flights_climbed", "爬楼", "层", "活动", 0, "neutral", "爬升楼层数");
        // 身体成分
        def("weight_kg", "体重", "kg", "身体", 1, "neutral", "体重，可来自体脂秤或手动记录");
        def("body_fat_pct", "体脂率", "%", "身体", 1, "neutral", "体脂百分比，可来自体脂秤或手动记录");
        def("lean_mass_kg", "去脂体重", "kg", "身体", 1, "neutral", "去脂体重");
        def("bmi", "BMI", "", "身体", 1, "neutral", "体重指数，由身高与体重计算");
        def("waist_cm", "腰围", "cm", "身体", 1, "lower", "手动录入的腰围");
        def("skeletal_muscle_kg", "骨骼肌量", "kg", "身体", 1, "neutral", "体脂秤估算的骨骼肌重量");
        def("wrist_temp_c", "手腕温度", "°C", "身体", 2, "neutral", "睡眠时手腕温度（Series 8 及以上才有）");
        def("blood_glucose", "血糖", "mmol/L", "代谢", 1, "neutral", "手动录入的血糖值");
        // 听力
        def("audio_exposure", "环境噪音", "dB", "听力", 0, "lower", "环境声暴露水平");
        def("headphone_audio", "耳机音量", "dB", "听力", 0, "lower", "耳机音频暴露水平");
        def("mindful_minutes", "正念分钟", "分钟", "心理", 0, "higher", "正念/呼吸练习时长");
        def("stand_minutes", "站立时间", "分钟", "活动", 0, "higher", "一天中起身站立活动的时间");
        def("stand_hours", "站立达标小时", "小时", "活动", 0, "higher", "每小时起身活动 1 分钟达标的小时数");
        def("cycling_distance_km", "骑行距离", "km", "活动", 2, "higher", "骑行累计距离");
        def("physical_effort", "体力活动强度", "MET·min", "活动", 0, "higher", "以 MET 加权的体力活动量");
        def("walking_speed", "步行速度", "km/h", "步态", 2, "higher", "日常步行速度");
        def("walking_step_length", "步幅", "cm", "步态", 1, "higher", "步行步幅长度");
        def("walking_asymmetry_pct", "步行不对称性", "%", "步态", 1, "lower", "左右脚步行时间的不对称比例");
        def("walking_double_support_pct", "双支撑时间占比", "%", "步态", 1, "lower", "双脚同时着地时间占比");
        def("stair_speed_up", "上楼速度", "m/s", "步态", 2, "higher", "上楼梯速度");
        def("stair_speed_down", "下楼速度", "m/s", "步态", 2, "higher", "下楼梯速度");

        HAE_NAME_MAP.put("heart_rate", "heart_rate");
        HAE_NAME_MAP.put("resting_heart_rate", "resting_heart_rate");
        HAE_NAME_MAP.put("heart_rate_variability", "hrv_sdnn");
        HAE_NAME_MAP.put("heart_rate_variability_sdnn", "hrv_sdnn");
        HAE_NAME_MAP.put("heart_rate_recovery", "heart_rate_recovery");
        HAE_NAME_MAP.put("walking_heart_rate_average", "walking_heart_rate");
        HAE_NAME_MAP.put("blood_oxygen_saturation", "oxygen_saturation");
        HAE_NAME_MAP.put("oxygen_saturation", "oxygen_saturation");
        HAE_NAME_MAP.put("respiratory_rate", "respiratory_rate");
        HAE_NAME_MAP.put("vo2_max", "vo2_max");
        HAE_NAME_MAP.put("atrial_fibrillation_burden", "atrial_fibrillation_burden");
        HAE_NAME_MAP.put("apple_sleeping_breathing_disturbances", "breathing_disturbances");
        HAE_NAME_MAP.put("step_count", "step_count");
        HAE_NAME_MAP.put("active_energy", "active_energy");
        HAE_NAME_MAP.put("basal_energy_burned", "basal_energy");
        HAE_NAME_MAP.put("apple_exercise_time", "exercise_minutes");
        HAE_NAME_MAP.put("walking_running_distance", "distance_km");
        HAE_NAME_MAP.put("flights_climbed", "flights_climbed");
        HAE_NAME_MAP.put("weight_body_mass", "weight_kg");
        HAE_NAME_MAP.put("body_fat_percentage", "body_fat_pct");
        HAE_NAME_MAP.put("lean_body_mass", "lean_mass_kg");
        HAE_NAME_MAP.put("apple_sleeping_wrist_temperature", "wrist_temp_c");
        HAE_NAME_MAP.put("audio_exposure", "audio_exposure");
        HAE_NAME_MAP.put("environmental_audio_exposure", "audio_exposure");
        HAE_NAME_MAP.put("headphone_audio_exposure", "headphone_audio");
        HAE_NAME_MAP.put("mindful_minutes", "mindful_minutes");
        HAE_NAME_MAP.put("blood_glucose", "blood_glucose");
        HAE_NAME_MAP.put("apple_stand_time", "stand_minutes");
        HAE_NAME_MAP.put("apple_stand_hour", "stand_hours");
        HAE_NAME_MAP.put("cycling_distance", "cycling_distance_km");
        HAE_NAME_MAP.put("physical_effort", "physical_effort");
        HAE_NAME_MAP.put("stair_speed_up", "stair_speed_up");
        HAE_NAME_MAP.put("stair_speed_down", "stair_speed_down");
        HAE_NAME_MAP.put("walking_asymmetry_percentage", "walking_asymmetry_pct");
        HAE_NAME_MAP.put("walking_double_support_percentage", "walking_double_support_pct");
        HAE_NAME_MAP.put("walking_speed", "walking_speed");
        HAE_NAME_MAP.put("walking_step_length", "walking_step_length");
        HAE_NAME_MAP.put("stand_minutes", "stand_minutes");
        HAE_NAME_MAP.put("stand_hours", "stand_hours");
        HAE_NAME_MAP.put("cycling_distance_km", "cycling_distance_km");
    }

    public static List<MetricDef> all() { return new ArrayList<>(DEFS.values()); }

    /** Metrics whose daily value is a SUM of samples (counts/energy/distance...), not an average. */
    private static final java.util.Set<String> CUMULATIVE = java.util.Set.of(
            "step_count", "active_energy", "basal_energy", "exercise_minutes", "distance_km",
            "cycling_distance_km", "flights_climbed", "stand_minutes", "stand_hours", "mindful_minutes");

    public static boolean isCumulative(String metric) {
        return metric != null && CUMULATIVE.contains(metric);
    }

    public static MetricDef get(String code) { return DEFS.get(code); }

    public static String haeNameToCode(String haeName) {
        if (haeName == null) return null;
        String raw = haeName.trim();
        if (raw.isEmpty()) return raw;
        String n = raw.toLowerCase();
        if (HAE_NAME_MAP.containsKey(n)) return HAE_NAME_MAP.get(n);
        if (DEFS.containsKey(n)) return n;
        // also accept the Chinese display name, e.g. "腰围" -> waist_cm
        for (MetricDef d : DEFS.values()) {
            if (d.name().equals(raw)) return d.code();
        }
        // unknown / custom metric: keep the user's text as the metric code
        return raw;
    }
}
