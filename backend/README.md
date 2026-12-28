# backend — Apple Watch Doctor 后端

Java 17 · Spring Boot 3.2.5 · Spring JDBC (JdbcTemplate) · H2 2.2 文件库 · Spring Security（自实现 HS256 JWT）· Maven。

## 为什么是这些选型

| 选型 | 原因 |
|---|---|
| H2 文件库 | 个人单用户数据量小；服务器 1.7GB 内存不装 MySQL/Postgres，零运维，备份=拷贝一个 `.mv.db` 文件 |
| JdbcTemplate 而非 JPA | 启动快（~5s）、内存小（常驻 ~200MB，`-Xmx384m`）、聚合 SQL 完全可控 |
| 自实现 JWT（`JwtService`） | 不引第三方 JWT 库，HS256 手写 70 行，避开依赖与 Java 17 兼容问题 |
| 规则引擎与 LLM 分离 | 能算的都确定性计算（可复现、可测试、便宜），模型只做解释与建议，失败时自动降级模板 |

## 目录

```
src/main/java/com/appwatchdoctor/
├── WatchDoctorApplication.java
├── config/
│   ├── AppProperties.java      # watchdoctor.* 配置绑定
│   ├── JwtService.java         # HS256 签发/校验（30 天）
│   ├── JwtAuthFilter.java      # Bearer → SecurityContext（principal=userId）
│   ├── SecurityConfig.java     # /api/auth/login、/api/v1/** 公开；其余 /api/** 需登录
│   └── DataInitializer.java    # 首次启动：admin 账号 + 档案 + 默认设置（Bark 地址、ingestKey）
├── domain/
│   ├── Settings.java           # 存为 JSON：timezone/push/schedule/llm/ingestKey
│   └── MetricCatalog.java      # 指标字典 + HAE 名称映射
├── repo/Db.java                # 所有 SQL（样本/睡眠/运动/ECG/发现/报告/目标/用量/日志/任务锁）
├── service/
│   ├── IngestService.java      # HAE REST v2 / 简化 JSON 解析、单位归一、去重
│   ├── XmlImportService.java   # export.xml 流式解析（StAX）
│   ├── RuleEngine.java         # 12 条规则 + 个人基线（中位数/MAD）
│   ├── GoalService.java        # 目标可行性（线性回归 + 健康速度上限）
│   ├── SummaryBuilder.java     # 生成给 LLM 的压缩数据包（几百 token）
│   ├── LlmClient.java          # OpenAI 兼容 /chat/completions + token 记账
│   ├── ReportService.java      # 日/周/月报生成、JSON→Markdown、模板降级、推送
│   ├── PushService.java        # Bark 推送 + dedupe + alerts 记录
│   ├── Scheduler.java          # 每 30s 检查，job_runs 去重，补跑
│   ├── TestDataService.java    # 90 天演示数据（test 标记，可清除）
│   └── SummaryBuilder / ...
└── web/
    ├── AuthController.java     # /api/auth/*
    ├── IngestController.java   # /api/v1/*（X-API-Key / ?key=）
    ├── ApiController.java      # /api/dashboard|metrics|reports|goals|measurements|settings|usage|admin|ask
    └── Json.java               # JDBC 行 → 小写 key + 时间字符串
src/main/resources/
├── application.yml
└── schema.sql                  # 幂等建表（H2）
```

## 本地构建 / 运行

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 17)   # 需要 JDK 17
mvn -DskipTests package
java -jar target/appwatchdoctor.jar \
  --SERVER_PORT=18080 --WATCHDOCTOR_DATA_DIR=./data \
  --ADMIN_PASSWORD=watchdoctor --SCHEDULER_ENABLED=false
# 前端在 ../frontend 下 npm run dev（Vite 代理 /api → 127.0.0.1:18080）
```

环境变量见 `docs/DEPLOYMENT.md` §4。**本仓库的正式构建与运行都在服务器上进行**（`scripts/deploy.sh`）。

## 表结构（schema.sql）

`users` · `profile` · `user_settings(payload CLOB)` · `raw_samples(user_id, metric, ts, val, v_min, v_max, unit, source, test)` 唯一键 `(user,metric,ts,source)` · `sleep_sessions(night_date, asleep_min, deep_min, rem_min, core_min, awake_min, in_bed_min, sleep_start, sleep_end)` 唯一键 `(user,night,source)` · `workouts(external_id 唯一)` · `ecg_records` · `findings(finding_date, rule_id 唯一)` · `reports(kind, period_start 唯一)` · `goals` · `alerts(dedupe_key 唯一)` · `llm_usage` · `ingest_log` · `job_runs(job, run_key 唯一)`。

> 注意：H2 2.x 把 `VALUE`/`DAY`/`JSON` 当关键字，所以列名用 `val` / `finding_date` / `payload`，SQL 里不要改回去。

## 测试与排错

- 健康检查：`GET /api/v1/ping`
- 日志：`/opt/appwatchdoctor/logs/app.log`
- 重算规则：上报/手动记录会自动对涉及日期重跑；或用 `POST /api/admin/seed-test-data` 全量重算
