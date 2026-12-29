package com.appwatchdoctor.domain;

/** User settings persisted as a JSON blob in user_settings.json */
public class Settings {
    public String timezone = "Asia/Shanghai";
    public Push push = new Push();
    public Schedule schedule = new Schedule();
    public Llm llm = new Llm();
    public String ingestKey = "";
    /** day the waist plan started (yyyy-MM-dd), set on first plan access */
    public String planStartDate = "";
    /** include samples flagged as test data when generating reports (default true so the demo works) */
    public boolean includeTestData = true;

    public static class Push {
        public boolean enabled = true;
        /** e.g. https://api.day.app/xxxxxxxxx  (no trailing slash) */
        public String barkBaseUrl = "";
        public String group = "appwatchdoctor";
        public String sound = "";
        public String level = "";
        public String icon = "";
        /** optional click-through url shown in the app */
        public String clickUrl = "";
    }

    public static class Schedule {
        public boolean dailyEnabled = true;
        public String dailyTime = "07:30";
        public boolean weeklyEnabled = true;
        /** 1 = Monday ... 7 = Sunday */
        public int weeklyDay = 7;
        public String weeklyTime = "20:00";
        public boolean monthlyEnabled = true;
        /** 1..28 */
        public int monthlyDay = 1;
        public String monthlyTime = "09:00";
        public boolean anomalyEnabled = true;
        public boolean planMorningEnabled = true;
        public String planMorningTime = "07:00";
        public boolean planWorkoutEnabled = true;
        public String planWorkoutTime = "18:30";
    }

    public static class Llm {
        public boolean enabled = true;
        public String baseUrl = "https://api.deepseek.com/v1";
        public String apiKey = "";
        public String model = "deepseek-chat";
        public double temperature = 0.3;
        public int maxTokens = 1600;
        public String systemPromptExtra = "";
    }
}
