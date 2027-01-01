# 接口说明（API）

- 基地址（网页同源）：`http://139.9.131.21/watchdoctor/api`（备用：`http://<ip>:18081/api`）
- 需要登录的接口：请求头 `Authorization: Bearer <JWT>`
- 数据上报接口：请求头 `X-API-Key: <接入密钥>`（也接受 `Authorization: Bearer <接入密钥>` 或 `?key=`）
- 时间字段一律为服务器本地时间（`Asia/Shanghai`），格式 `yyyy-MM-dd` 或 `yyyy-MM-ddTHH:mm:ss`

## 1. 认证

| 方法 | 路径 | 请求体 | 返回 |
|---|---|---|---|
| POST | `/api/auth/login` | `{"username":"admin","password":"..."}` | `{"token":"...","userId":1,"username":"admin","expiresInDays":30}` |
| GET | `/api/auth/me` | — | `{"id":1,"username":"admin","profile":{...}}` |
| POST | `/api/auth/password` | `{"oldPassword":"...","newPassword":"..."}` | `{"ok":true}` |

JWT 为 HS256，`sub` 为 userId，30 天过期。

## 2. 数据上报（公开，API Key 鉴权）

### 2.1 `POST /api/v1/ping`
健康检查，返回 `{"ok":true,"service":"appwatchdoctor","time":"..."}`。

### 2.2 `POST /api/v1/ingest`

> 容错：路径尾部的空白（Health Auto Export 里 URL 多打一个空格，会以 `/api/v1/ingest%20` 到达）会被 nginx 重写与后端 `PathNormalizeFilter` 自动去掉，按正常 `/api/v1/ingest` 处理。
接受 **Health Auto Export REST API（Export Version 2）** 格式的原生 payload，也接受简化格式。可选参数 `?test=true` 把这次上报标记为测试数据；可选 `?key=<接入密钥>`。

Health Auto Export 格式（节选）：

```json
{
  "data": {
    "metrics": [
      {"name": "resting_heart_rate", "units": "bpm",
       "data": [{"date": "2026-12-28 07:00:00 +0800", "qty": 58}]},
      {"name": "heart_rate", "units": "bpm",
       "data": [{"date": "2026-12-28 08:00:00 +0800", "Min": 62, "Avg": 72, "Max": 88}]},
      {"name": "blood_oxygen_saturation", "units": "%",
       "data": [{"date": "2026-12-28 02:00:00 +0800", "qty": 0.97}]},
      {"name": "sleep_analysis", "units": "hr",
       "data": [{"date": "2026-12-28 00:00:00 +0800", "totalSleep": 7.5, "asleep": 7.2,
                 "core": 3.6, "deep": 1.4, "rem": 2.2,
                 "sleepStart": "2026-12-27 23:00:00 +0800", "sleepEnd": "2026-12-28 06:20:00 +0800", "inBed": 8.0}]}
    ],
    "workouts": [
      {"id": "uuid", "name": "Running", "start": "...", "end": "...", "duration": 2400,
       "distance": {"qty": 4.8, "units": "km"},
       "activeEnergyBurned": {"qty": 320, "units": "kcal"},
       "heartRate": {"avg": {"qty": 150}, "max": {"qty": 172}, "min": {"qty": 110}}}
    ],
    "ecg": [{"date": "...", "classification": "Sinus Rhythm", "averageHeartRate": {"qty": 64}, "duration": 30}]
  }
}
```

- 睡眠既接受**汇总格式**（含 `totalSleep`），也接受**逐段格式**（`startDate`/`endDate`/`value` = Awake/REM/Core/Deep/In Bed）。
- `blood_oxygen_saturation` 传 0.97（比例）或 97（百分数）都可以；体重 `lb`、距离 `mi`、温度 `degF` 会自动换算。
- 血氧值 ≤ 1.5 会按比例 ×100。

简化格式（快捷指令 / curl 用）：

```json
{
  "samples": [
    {"metric": "resting_heart_rate", "value": 58, "ts": "2026-12-28T07:00:00+08:00"},
    {"metric": "weight_kg", "value": 71.8, "source": "manual"}
  ],
  "sleep": [{"night": "2026-12-28", "asleepMin": 430, "deepMin": 78, "remMin": 96, "coreMin": 256, "inBedMin": 460, "sleepStart": "2026-12-27T23:10:00", "sleepEnd": "2026-12-28T06:50:00"}],
  "workouts": [{"name": "Running", "start": "2026-12-28T18:30:00", "end": "2026-12-28T19:12:00", "duration": 2520, "distanceKm": 5.2, "activeEnergy": 420, "avgHr": 150}]
}
```

返回：`{"ok":true,"samples":3,"workouts":1,"sleep":1,"ecg":1,"dates":1}`；密钥错误 `401 {"error":"invalid api key"}`。

去重：同一 `(user, metric, 时间戳, source)` 覆盖写（`MERGE`），重复推送不会重复计数。

入库后会立刻对涉及的日期跑规则引擎；**非测试数据**命中橙/红时会即时推送（同一天同一规则只推一次）。

### 2.3 `POST /api/v1/ingest/xml?key=...`
`multipart/form-data`，字段 `file` = Apple「健康」导出的 `export.xml`。流式解析（StAX），导入数量型 Record 与 Workout：

- 映射：`HKQuantityTypeIdentifierHeartRate→heart_rate`、`RestingHeartRate→resting_heart_rate`、`HeartRateVariabilitySDNN→hrv_sdnn`、`OxygenSaturation→oxygen_saturation`、`RespiratoryRate→respiratory_rate`、`VO2Max→vo2_max`、`StepCount→step_count`、`ActiveEnergyBurned→active_energy`、`BodyMass→weight_kg`、`BodyFatPercentage→body_fat_pct` 等（完整表见 `XmlImportService.HK_MAP`）
- 睡眠 `HKCategoryTypeIdentifierSleepAnalysis` 按夜晚聚合为 `sleep_sessions`（actual asleep < 90 分钟忽略）
- 累计型指标的 source 记为 `xml:watch` / `xml:other`（按 sourceName 是否含 Watch 判断）
- 返回 `{"samples":N,"workouts":M,"skipped":K,"daysEvaluated":D,"perMetric":{...}}`

## 3. 概览与指标

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/dashboard?date=YYYY-MM-DD` | 仪表盘聚合：8 张指标卡（value/baseline/deltaPct/status/spark）、近 14 天 findings、报告摘要、目标可行性、睡眠、ECG、运动、alerts、接入日志、newestSample、sampleCount |
| GET | `/api/metrics/catalog` | 指标字典：`[{code,name,unit,group,precision,better,desc}]`；内置 35 项 + 数据库里出现过的**自定义指标**（`group=自定义`，name=code） |
| GET | `/api/metrics/series?metric=&from=&to=` | 日级序列 `{metric,from,to,points:[{date,avg,min,max,count}],median,count,meta}`；`sleep_*` 伪指标由睡眠表计算 |
| GET | `/api/metrics/raw?metric=&from=&to=&limit=200` | 原始样本（新→旧） |
| GET | `/api/sleep?from=&to=` | 睡眠夜表 |
| GET | `/api/workouts?from=&to=` | 运动记录 |
| GET | `/api/ecg` | 心电图记录（最近 100 条） |
| GET | `/api/findings?from=&to=` | 规则发现 |

自定义指标：`POST /api/goals` 与 `POST /api/measurements` 的 `metric` 可直接传任意中文/英文名称（如 `腹肌个数`），也会把内置指标的**中文名**自动映射到规范名（`腰围`→`waist_cm`、`体重`→`weight_kg`）；名称最长 64 字符。

累计型指标（`step_count` `active_energy` `basal_energy` `exercise_minutes` `distance_km` `cycling_distance_km` `flights_climbed` `stand_minutes` `stand_hours` `mindful_minutes`）的日值按 **(日期, 来源) 求和后取来源间最大值**（避免 iPhone/Apple Watch 重复计数，也避免 XML 与 HAE 日汇总重复）；其余指标取日平均。

指标命名（规范名）：`heart_rate` `resting_heart_rate` `hrv_sdnn` `heart_rate_recovery` `walking_heart_rate` `oxygen_saturation` `respiratory_rate` `breathing_disturbances` `vo2_max` `step_count` `active_energy` `basal_energy` `exercise_minutes` `distance_km` `flights_climbed` `weight_kg` `body_fat_pct` `lean_mass_kg` `waist_cm` `skeletal_muscle_kg` `wrist_temp_c` `atrial_fibrillation_burden` `audio_exposure` `headphone_audio` `systolic` `diastolic` `blood_glucose` `stand_minutes` `stand_hours` `cycling_distance_km` `physical_effort` `walking_speed` `walking_step_length` `walking_asymmetry_pct` `walking_double_support_pct` `stair_speed_up` `stair_speed_down`，睡眠伪指标：`sleep_asleep_min` `sleep_deep_min` `sleep_rem_min` `sleep_efficiency`。

HAE 名称映射：`heart_rate_variability→hrv_sdnn`、`blood_oxygen_saturation→oxygen_saturation`、`weight_body_mass→weight_kg`、`body_fat_percentage→body_fat_pct`、`active_energy→active_energy`、`basal_energy_burned→basal_energy`、`apple_exercise_time→exercise_minutes`、`walking_running_distance→distance_km`、`apple_sleeping_wrist_temperature→wrist_temp_c` 等（见 `MetricCatalog`）。

## 4. 报告

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/reports?kind=daily\|weekly\|monthly&limit=30` | 报告列表（不含正文） |
| GET | `/api/reports/{id}` | 报告详情：`content_md`（Markdown）、`structured_json`、`model`、`generated_by`（`llm` / `rule-template`）、`tokens_in/out`、`pushed` |
| POST | `/api/reports/{id}/push` | 立即把已有报告推送到 iPhone（Bark），不受「已推送」去重限制；未配置 Bark 返回 400。推送正文 = 标题 + 结论 + 2 条建议 + 首条「问医生回顾」 |
| POST | `/api/reports/generate` | 请求 `{"kind":"daily\|weekly\|monthly","date":"YYYY-MM-DD","push":false}`；日报 `date` 默认今天，周报为 date 往前 6 天，月报为 date 往前 29 天；`push:true` 生成后立即推送 |

生成逻辑：摘要包（`SummaryBuilder`）→ 配置了大模型则调用 → 解析 JSON → 渲染 Markdown；JSON 解析失败/空回复会自动放大 `max_tokens` 重试一次（推理型免费模型常把预算花在 reasoning 上），仍失败则用规则模板/字段补救解析（`generated_by=rule-template` 不消耗 token）。

摘要包里的两块动态内容：
- `waist_plan`：瘦腰计划当前状态（`plan_day`、`week`、`workout_today`、`today_tasks_done/total/pct`、`last7_days_checked`、`last7_tasks_checked`、`waist{current_cm,target_cm,target_date,verdict,trend_cm_per_week,latest_measured_cm}`）→ 日报/周报会提到今日打卡完成率与腰围目标进度；
- `asked_questions`：本周期内「问医生」里的提问与回答（`[{date,question,answer}]`，最多 15 条，答案截断 600 字）→ 大模型输出到 `qa_knowledge:[{question,takeaway}]`，周报里渲染为「## 本周问医生知识回顾」，推送正文也会带首条要点。

## 5. 目标

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/goals` | 目标列表（含可行性评估字段） |
| GET | `/api/goals/{id}` | 单个目标 + `series`（历史点，用于绘图；回归窗口为最近 90 天，目标早于 90 天则从开始日前 7 天算起） |
| POST | `/api/goals` | `{"metric":"weight_kg","targetValue":69,"targetDate":"2027-03-31","startDate":"2026-12-28","note":"..."}`；`startValue` 省略时取最新测量 |
| PUT | `/api/goals/{id}` | 同上字段，任意子集；`status`：`active` / `done` / `cancelled` |
| DELETE | `/api/goals/{id}` | 删除 |

可行性字段：`currentValue` `startValue` `progressPct` `daysLeft` `trendPerWeek` `projectedValue` `requiredPerWeek` `safePerWeek` `verdict` `verdictLabel` `message` `advice`。
`verdict`：`REACHED` / `ON_TRACK` / `ACHIEVABLE` / `AGGRESSIVE` / `UNREALISTIC` / `INSUFFICIENT` / `EXPIRED` / `CLOSED`。
算法：对最近测量点做最小二乘线性回归（≥3 个点）→ 外推到目标日；所需周速度与「健康上限」比较（体重：0.7%/周 ≈ 0.5 kg/周；体脂率 0.5 个百分点/周；腰围 0.75 cm/周；其余按 1%/周 或自定义）。

## 6. 手动测量

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/measurements` | `{"metric":"weight_kg","value":71.8,"ts":"2026-12-28T07:10:00","note":"..."}`；`ts` 省略为当前时间；写入 `source=manual` 并重算当天规则 |
| GET | `/api/measurements?metric=&limit=100` | 手动记录（`source=manual`） |
| DELETE | `/api/measurements/{id}` | 删除一条样本 |

## 7. 设置

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/settings` | `{timezone, includeTestData, ingestKey, push:{...}, schedule:{...}, llm:{enabled,baseUrl,model,temperature,maxTokens,systemPromptExtra,hasApiKey,apiKey:""}, profile:{displayName,gender,birthDate,heightCm}}` |
| PUT | `/api/settings` | 同结构（字段可缺省）；`llm.apiKey` 留空表示不修改，`llm.clearApiKey=true` 清除；`profile` 传 `{displayName,gender,birthDate,heightCm}` |
| POST | `/api/push/test` | 发一条测试 Bark 推送 |
| POST | `/api/settings/rotate-ingest-key` | 轮换接入密钥，返回新 `ingestKey` |

`schedule` 字段：`dailyEnabled` `dailyTime`(HH:mm) `weeklyEnabled` `weeklyDay`(1=周一…7=周日) `weeklyTime` `monthlyEnabled` `monthlyDay`(1–28) `monthlyTime` `anomalyEnabled`。
`push` 字段：`enabled` `barkBaseUrl` `group` `sound` `level` `icon` `clickUrl`。

## 8. 用量 / 通知 / 日志 / 管理

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/usage?days=30` | `{totals:{calls,prompt_tokens,completion_tokens,total_tokens,failed_calls}, byDay:[{d,calls,prompt_tokens,completion_tokens,total_tokens,ok_calls}], byPurpose:[...], byModel:[...], llmConfigured}` |
| GET | `/api/alerts?limit=30` | 推送记录（kind: `daily`/`weekly`/`monthly`/`anomaly`/`test`；status: `sent`/`failed`/`pending`） |
| GET | `/api/ingest/logs?limit=30` | 上报日志 |
| POST | `/api/admin/seed-test-data?days=90` | 生成演示数据（`test=true`，并生成当天日报 + 近 7 天周报） |
| DELETE | `/api/admin/test-data` | 清除所有 `test=true` 的样本/睡眠/运动/ECG/发现/报告 |
| POST | `/api/admin/import-xml`（multipart `file`，需登录） | 网页上传 `export.xml`（同 2.3，限 500MB，**大文件请用下面这个**） |
| POST | `/api/admin/import-xml-path` | `{"path":"/opt/appwatchdoctor/import/export.xml.gz","replace":true}`，服务器本地路径（仅允许 import 目录内，支持 `.gz` 在线解压），`replace` 先删掉上次 xml 导入的数据；返回 `{samples,workouts,sleep,skipped,records,daysEvaluated,seconds,perMetric}` |
| DELETE | `/api/admin/metrics/{metric}` | 删除某指标的全部样本（清理错误命名的自定义指标），返回 `{ok,deleted}` |
| POST | `/api/ask` | `{"question":"..."}` → `{answer, model, tokens}`；未配置大模型时 `400`。**每次成功问答都会写入 `ask_history` 表**（问题、回答、模型、tokens、时间） |
| GET | `/api/ask/history?limit=50` | 问医生历史记录（新→旧） |
| DELETE | `/api/ask/history/{id}` | 删除一条问答（删除后不会进入周报的「问医生知识回顾」） |

## 8.1 瘦腰计划（公开令牌，无需登录）

令牌：`k = base64url("userId|yyyy-MM-dd") + "." + HMAC-SHA256(secret, "userId|yyyy-MM-dd")`，每天一个，签发当天 + 次日宽限；只能查看今日计划 / 打卡 / 记腰围。

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/public/plan?k=<令牌>` | 今日计划：`{date,weekday,dayIndex,totalDays,weekIndex,planStart,timetable[],workoutTitle,workoutSummary,workout[],progress{done,total,pct},waist{goal,latestValue},stats{daysCheckedLast7,tasksCheckedLast7},tips[],planWeeks[]}` |
| POST | `/api/public/plan/complete` | `{"k":"<令牌>","taskKey":"w5_2","done":true}` → 打勾/取消**训练动作**，返回 `{ok,progress}`（progress = 今日训练 done/total/pct）。**只接受训练键 `w<星期>_<n>`**；时刻表/饮食键（`t_*`）或未知键返回 400「只有今日训练项目可以打卡」 |
| POST | `/api/public/plan/waist` | `{"k":"<令牌>","value":88.5}` → 记录今日腰围（cm，50–200），返回 `{ok,waist}` |
| GET | `/api/plan/link`（需登录） | 返回今日 `{date,token,url}`（登录后侧边栏「瘦腰计划」用） |
| POST | `/api/plan/push`（需登录） | `{"kind":"morning"|"workout"}` → 立即强制推送今日时刻表 / 今日训练到 Bark |

计划返回：`timetable[]` 为**只读建议**（`checkable:false`、无 done 状态）；`workout[]` 为可打卡动作（`key,name,prescription,tip,image,done`），`image` 是前端示意图键（`dead_bug/plank/glute_bridge/bird_dog/walk/squat/pushup/row/walk_bike/stretch/side_plank/crunch/leg_raise/split_squat/single_leg_bridge/walk_run/stroll/meal_prep`）。`progress` 只统计训练动作；`stats.daysCheckedLast7/tasksCheckedLast7` 只统计 `w*` 训练键。计划内容与说明见 `docs/WAIST_PLAN.md`。
`settings.schedule` 新增：`planMorningEnabled` `planMorningTime`(默认 07:00) `planWorkoutEnabled` `planWorkoutTime`(默认 18:30)；`settings.planStartDate` 为计划开始日（首次访问自动设为当天）。

## 9. 规则 ID 一览

| rule_id | 级别 | 触发 |
|---|---|---|
| `RHR_RISE` | yellow | 当日静息心率 ≥ 28 天基线中位数 + 5 bpm |
| `RHR_HIGH` | orange | 当日静息心率 > 100 bpm |
| `HRV_DROP` | yellow | 当日 HRV < 基线中位数的 72% |
| `SPO2_LOW` | orange | 当日任意血氧采样 < 90% |
| `SPO2_TREND` | yellow | 近 7 天中位数比此前 21 天低 ≥ 2 个百分点 |
| `RR_UP` | orange | 近 7 天睡眠呼吸频率均值比此前 21 天高 ≥ 2 次/分 |
| `SLEEP_SHORT` | yellow | 前一晚实际睡眠 < 360 分钟 |
| `AFIB_ECG` | red | 当日 ECG 分类含 Atrial / 房颤 |
| `AFIB_BURDEN` | orange | 房颤负荷 > 5% |
| `OVERLOAD` | orange | 7 天日均活动能量 / 此前 21 天 > 1.45 且 HRV 低于基线 |
| `VO2_DECLINE` | yellow | 近 30 天 VO₂max 中位数比此前 30 天低 ≥ 2 |
| `WEIGHT_CHANGE` | yellow | 近 7 天体重中位数比此前 21 天变化 ≥ 2 kg |

级别：`yellow`=留意、`orange`=需关注、`red`=尽快就医评估。`orange`/`red` 在实时上报时触发 Bark 即时推送（去重键 `anomaly:<date>:<rule_id>`）。
