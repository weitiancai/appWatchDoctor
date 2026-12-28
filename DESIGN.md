# Apple Watch 医生（App Watch Doctor）— 系统设计 v0.1

> 状态：**v1.0 已落地**（决策记录见文末 §13，在线地址见 README）
> 定位：**个人健康数据中枢 + AI 健康解读助手**。不是医疗器械，不做诊断，不替代就诊。
> 主力生态：Apple Watch Series 7 → iPhone「健康」App → 自建 Linux 服务器（Java/Spring Boot）→ 云端大模型 → Web（桌面/手机/平板）→ Bark 推送 iPhone。

---

## 1. 目标与边界

**要解决的痛点**

1. 数据进来了但没人看：Apple Watch 每天产生几百条样本，用户不会主动打开健康 App。
2. Apple 原生反馈太浅：只有几张趋势图和零散通知，没有"综合判断"。
3. 需要"有人每天早上告诉我：今天身体怎么样，要不要注意什么"。

**系统做三件事**

| 能力 | 说明 |
|---|---|
| 采集 | 把 HealthKit 里与 Apple Watch S7 有关的指标增量同步到自己的库 |
| 分析 | 先做确定性的统计/规则（基线偏离、阈值、趋势），再交给大模型做解释与建议 |
| 呈现 | 每日简报、每周周报、异常即时提醒、可追问的对话 |

**明确不做**

- 不出具诊断结论、不开药、不做剂量建议、不做药物相互作用判断。
- 不用于急救。出现红旗症状（胸痛、晕厥、静息心率 >150 持续、血氧 <90% 持续等）直接提示拨打急救电话。
- 不做"健康评分"式的伪精确打分（最多给"偏离个人基线的程度"）。

---

## 2. Apple Watch Series 7 到底能采集什么（重点）

### 2.1 硬件事实（Series 7，2021，watchOS 9/10/11 可升至最新 watchOS）

传感器清单（Apple 官方规格）：第三代光学心率传感器、电极式心率传感器（ECG）、血氧传感器（红光/红外 LED + 光电二极管）、加速度计（最高 32g，支持跌倒检测）、陀螺仪、常亮高度计、指南针、环境光传感器、GPS/GNSS、NFC。

**关键结论：S7 没有皮肤温度传感器（Series 8 起才有），没有血压测量，没有睡眠呼吸暂停通知（需 Series 9/Ultra 2），没有「高血压通知」（需 Series 9+）。** 这些在 S7 上无论怎么折腾都拿不到，设计时必须排除。

### 2.2 可获得的指标（按 HealthKit 数据类型）

| 指标 | HealthKit 标识 | 采集方式 | 实际采样节奏（重要） | S7 |
|---|---|---|---|---|
| 心率 | `HKQuantityTypeIdentifierHeartRate` | 光学，自动后台 + 运动高频 | 静息时约每 5–30 分钟一次（非连续）；体能训练时秒级 | ✅ |
| 静息心率 | `...restingHeartRate` | 系统每日推算 | 每天 1 条 | ✅ |
| 步行平均心率 | `...walkingHeartRateAverage` | 系统推算 | 不定期 | ✅ |
| 心率变异性 HRV(SDNN) | `...heartRateVariabilitySDNN` | 光学，静息/睡眠/正念时采样 | **很稀疏**，睡眠中若干次，不是连续值 | ✅ |
| 心率恢复（1 分钟） | `...heartRateRecoveryOneMinute` | 运动后测算 | 每次运动后 | ✅ |
| 心电图 ECG | `HKElectrocardiogram` | 电极，**手动**按压 30 秒 | 单导联（≈I 导联），含波形 + 分类（窦性/房颤/高心率/低心率/不确定） | ✅（22 岁+，地区可用） |
| 血氧 SpO₂ | `...oxygenSaturation` | 光学，后台/睡眠/手动 | 夜间批量 + 手动测量，非实时连续 | ✅（注意：美国进口机型 2024 年起该功能被禁；非美版正常） |
| 呼吸频率 | `...respiratoryRate` | 睡眠中由心率/加速度推算 | 睡眠期间 | ✅ |
| 心肺适能 VO₂max | `...vo2Max` | 户外步行/跑步等估算 | 每次符合条件的户外运动 | ✅ |
| 睡眠分期 | `HKCategoryTypeIdentifierSleepAnalysis` | 加速度计 + 心率 | 每晚，含清醒/REM/核心/深度 | ✅（watchOS 9+） |
| 房颤负荷 | `...atrialFibrillationBurden` | 系统推算（周级） | 每周 1 条（需先开启 AFib History） | ✅（iOS 16+） |
| 心律不齐通知 | 通知事件（非样本） | 后台不规则节律检测 | 偶发 | ✅ |
| 高/低心率通知 | 通知事件 | 静息阈值（高 >120 / 低 <50，可调） | 偶发 | ✅ |
| 活动与运动 | `HKWorkout`、步数、距离、爬楼、站立、活动能量 | 加速度计 + GPS | 全天 / 按 workout | ✅ |
| 听力 | 环境声级 `environmentalAudioExposure`、耳机音量 | 麦克风（仅噪音 App 运行时）/ 耳机 | 间断 | ✅ |
| 正念 / 心态 | `mindfulSession`、`stateOfMind` | 手输/正念 App | 手动 | ✅ |
| 用药、症状、体重、月经 | `medicationStatement`、`symptom`、`bodyMass`、`menstrualFlow` | 手动或第三方秤/App | 手动 | ✅（非手表产出） |

**S7 拿不到的（不要写进需求）**：手腕皮温 / 夜间体温、排卵估算、血压、高血压通知、睡眠呼吸暂停通知、血氧后端的"低血氧提醒"、双指互点、连续血糖。

### 2.3 采集链路的技术约束（这是整个架构的地基）

1. **HealthKit 只能由 iOS/watchOS App 读取，没有任何服务器 API。** 手表把数据写进 iPhone 健康数据库，数据出不去，除非 iPhone 上有个东西去读它。所以"服务器直连 Apple"不存在。
2. **数据不是流式的**：心率 5–30 分钟一条、HRV 一晚几条、血氧一晚一批、ECG 手动。所以系统设计成"**日级聚合 + 异常事件**"驱动的，不要做实时看板幻想。
3. **后台读取受限**：`HKObserverQuery` + `enableBackgroundDelivery` 的唤醒频率由系统决定（心率类约每小时级甚至更少，且受低电量模式/后台刷新开关影响）。App 被杀死后仍有有限唤醒，但不能保证准时。
4. **权限按类型逐项授权**，读权限可被用户单独关闭；被拒的类型要能降级运行。
5. 苹果不允许把 HealthKit 数据用于广告/出售；App Store 上架需要隐私说明、审核较严；**自用签名（免费开发者账号 7 天过期 / 付费 $99 年）或 TestFlight 更省事**。

---

## 3. 总体架构

```
┌─ Apple Watch Series 7 ─┐
│ 光学心率 / 电极ECG / 血氧 │
│ 加速度计 / 陀螺仪 / GPS   │
└───────────┬──────────────┘
            │ 蓝牙 + 系统同步
┌───────────▼──────────────┐
│      iPhone 健康数据库     │
│        (HealthKit)        │
└───────────┬──────────────┘
            │ ① 采集层（三选一，见 §4）
            │    HealthKit 增量查询 → JSON 批量上报
            ▼
┌─────────────────────────────────────────────────────────┐
│                  Linux 服务器（Docker Compose）            │
│                                                          │
│  Ingest API ──► 归一化/单位换算 ──► PostgreSQL(+Timescale) │
│                                          │                │
│                        ┌─────────────────┴──────────┐     │
│                        ▼                            ▼     │
│                  规则/基线引擎                  LLM 编排层 │
│                  (确定性统计)            ┌─────────┴───────┐│
│                        │              │ 数据摘要压缩       ││
│                        │              │ 工具调用 query_*  ││
│                        │              │ RAG: 指南/文献     ││
│                        │              │ 多模型路由         ││
│                        └──────┬───────┴─────────────────┘│
│                               ▼                           │
│                     报告生成器（日/周/异常）               │
│                               │                           │
│                     通知网关 (APNs/Bark/Telegram/邮件)     │
└───────────────────────────────┬───────────────────────────┘
                                │ REST / SSE
        ┌───────────────┬───────┴───────┬──────────────┐
        ▼               ▼               ▼              ▼
   iPhone App      macOS 菜单栏     iPad App      Web/PWA（安卓）
   （主力）        （SwiftUI）      （同源）      （只读+对话）
```

**分层原则**：确定性计算与 LLM 分离。凡是能算的（基线、阈值、趋势、z-score、红旗）一律用代码算，LLM 只负责"解释、组织、给生活方式建议、生成追问"。这样可复现、可测试、便宜、少幻觉。

---

## 4. 采集层：三条路，先选一条

| 方案 | 做法 | 优点 | 代价 | 适合 |
|---|---|---|---|---|
| **A. 现成 App + Webhook** | iPhone 装 *Health Auto Export* 等，配置 REST/Webhook 把选定 HealthKit 类型按日/按小时 POST 到自建服务器 | **当天就能跑通**，零 iOS 开发 | 依赖第三方 App（付费/停更风险），字段与增量控制不完美 | MVP 验证，强烈推荐先走这条 |
| **B. 自研 iOS 伴侣 App** | SwiftUI + HealthKit：`HKStatisticsCollectionQuery`/`HKAnchoredObjectQuery` + 本地游标 + 后台任务 + 离线队列重传 | 完全可控，能做 Watch App / 复杂交互 / 本地通知 | 需要 Mac + Xcode + 开发者账号，签名/续期麻烦 | 长期正解 |
| **C. 手动导出 XML** | 健康 App「导出所有健康数据」→ 上传 `export.xml`（可能几百 MB）→ 服务端解析入库 | 零代码、零权限、完全离线 | 只能事后分析，不能"每天自动" | 先看历史数据/做基线冷启动 |

**建议**：A 跑通数据管道 + 分析 + 报告；同时用 C 导入一年历史做基线冷启动；B 作为二期把 A 替换掉。服务端只认**统一的入站 schema**，三条路输出同一格式，采集层可插拔。

**入站 schema（简化）**

```json
// POST /api/v1/ingest  (Bearer token)
{
  "device": "Apple Watch Series 7",
  "source": "health_auto_export|companion_app|xml_import",
  "cursor": "2026-01-01T00:00:00Z",
  "samples": [
    {"type": "heartRate", "value": 62, "unit": "count/min",
     "start": "2026-01-01T08:03:00Z", "end": "2026-01-01T08:03:00Z",
     "source": "Apple Watch", "meta": {}},
    {"type": "oxygenSaturation", "value": 0.97, "unit": "%"}
  ],
  "workouts": [{"activityType": "running", "durationMin": 42, "hrCurve": []}],
  "ecg": [{"id": "uuid", "classification": "sinusRhythm",
           "avgHr": 68, "recordedAt": "2026-01-01T09:00:00Z",
           "waveform": [/* 保留或丢弃，见隐私 */]}]
}
```

要点：按 `type + 时间` 幂等 upsert（重复上报不重复入库）；服务端保存每类指标的 `last_cursor`；单次请求限制体积（比如 ≤2MB，超了分片）；返回 `accepted / duplicates / unknownTypes`。

---

## 5. 数据模型（最小集）

| 表 | 作用 | 关键字段 |
|---|---|---|
| `raw_samples` | 原始样本（唯一真相源，只增不改） | id, user_id, type, value, unit, start_ts, end_ts, source, created_at；索引 (user_id, type, start_ts) |
| `daily_metrics` | 日级聚合（喂给规则与 LLM 的入口） | date, metric, avg/min/max/p50/p90, count, coverage_ratio |
| `baselines` | 个人基线 | metric, window(7/28/90d), median, mad, p10, p90, updated_at |
| `findings` | 规则引擎产出的"发现" | id, date, rule_id, severity(绿/黄/橙/红), metric, delta_z, title, detail, evidence_ref |
| `reports` | 日/周报 | id, kind, period, model, prompt_version, content_md, structured_json, tokens, created_at |
| `alerts` | 已发送的通知 | finding_id, channel, sent_at, acked |
| `ecg_records` | 心电图记录（波形可加密存或只存特征） | id, recorded_at, classification, avg_hr, avg_vent_rate, waveform_ref |
| `user_profile` | 档案（年龄/性别/身高体重/既往史/用药/目标/时区） | —— 这是 LLM 质量的关键，手工填一次 |
| `conversations` | 对话历史 | thread_id, role, content, refs |

`coverage_ratio`（当天某指标实际样本数 / 期望样本数）必须存：**数据稀疏时必须说"没测到"，而不能让模型脑补。**

---

## 6. 分析引擎（确定性部分）

### 6.1 基线方法

对每个指标做**个人化滚动基线**，不用人群均值：

- `median_28d` + `MAD`（中位数绝对偏差，稳）→ `robust_z = 0.6745 * (x - median) / MAD`
- 阈值分级：`|z| ≥ 2` 关注，`≥ 3` 警觉；对稀疏指标（HRV、血氧、呼吸频率）改用 7 天滚动中位数再比较，避免单点噪声。
- 同时算**趋势**（7d 均值斜率）与**节律**（睡眠规律性、入睡时间波动）。

### 6.2 规则清单（v1，全部可配置）

| 规则 | 触发条件（示例） | 级别 |
|---|---|---|
| 静息心率升高 | 7d 均值较基线 +5 bpm 且持续 3 天 | 黄 |
| 静息心率过高 | 单日 >100 且非运动 | 橙 |
| HRV 崩塌 | 7d 中位数较基线 -25% | 黄 |
| 夜间血氧低 | 睡眠期任意采样 <90%（连续 ≥2 条） | 橙（并提示若复现请就医） |
| 血氧趋势下降 | 7d 中位数较基线 -2% | 黄 |
| 呼吸频率升高 | 睡眠呼吸频率 7d 均值较基线 +2 次/分 | 橙 |
| 睡眠不足/不规律 | 周均 <6h 或入睡时间标准差 >60min | 黄 |
| 房颤相关 | 收到 AFib 通知 / AFib 负荷 >5% / ECG 分类非窦性 | 红（建议心内科） |
| 过度训练 | 训练负荷比 ACWR >1.5 且 HRV 下降 | 橙 |
| 心肺适能下降 | VO₂max 90d 斜率显著为负 | 黄 |
| 数据质量 | coverage_ratio < 0.3 | 灰（"本周数据不足，结论谨慎"） |

### 6.3 红旗（不经 LLM，直接出）

胸痛、晕厥、静息心率 >150、血氧 <90% 持续、ECG 判为房颤且伴症状 → 生成"立即就医/拨打急救"的固定文案 + 推送，LLM 不参与决策。

---

## 7. LLM 层

### 7.1 模型选择（可插拔 Provider 抽象）

| 路线 | 代表 | 适用 | 注意 |
|---|---|---|---|
| 闭源前沿 API | GPT / Claude / Gemini 最新版 | 表达、推理、综合建议质量最高 | 数据出境/隐私，需脱敏与告知；成本按 token |
| 开源医疗微调 | MedGemma（Google）、Meditron（EPFL）等 | 本地 8–24GB 显存可跑，隐私最好 | 中文与最新指南覆盖弱，综合问答能力弱于前沿模型 |
| 中文医疗模型 | 百川 Baichuan-M2、华佗 GPT 系等 | 中文医疗问答、国内合规部署 | 需自行评测，版本迭代快 |
| 混合（推荐） | 规则+本地小模型做初筛/隐私处理，前沿 API 做最终解释 | 平衡 | 多一跳，工程稍复杂 |

评测方式：自建 30–50 条"金标准场景"（每条给定数据摘要，期望的发现+级别+建议要点），换模型跑回归，避免"感觉变好了"。

### 7.2 调用形态（关键：不让模型吃原始数据）

1. **数据摘要包**（由代码生成，几百 token）：近 7/28 天各指标中位数、变化、异常日、睡眠摘要、运动摘要、数据完整度、用户档案（年龄/性别/主诉/目标/用药）。
2. **工具调用**：给模型 4–6 个函数：`get_timeseries(metric, from, to)`、`get_findings(date)`、`get_workouts(days)`、`search_guideline(query)`。模型想深挖就自己查，避免一次塞 50 万条样本。
3. **RAG**：权威来源本地化（WHO 身体活动指南、ESC 心血管预防、AHA 血压/血脂、中国高血压/糖尿病/睡眠相关指南、Apple 官方心率/ECG 说明）。回答必须带 `source_refs`（文档 id + 段落）。
4. **结构化输出**（JSON Schema 校验，失败重试一次）：
```json
{
  "summary": "一句话结论",
  "status": "good|watch|warn|urgent",
  "findings": [{"title": "", "severity": "yellow", "evidence": ["restingHr 7d +6bpm"], "plain_explanation": ""}],
  "questions_to_user": ["最近是否熬夜/发热/饮酒？"],
  "suggested_actions": [{"action": "", "why": "", "confidence": "high|low"}],
  "red_flags": [],
  "limitations": "手表数据非医疗级，结论仅供参考",
  "source_refs": ["esc-2021-cvd-prevention#s3.2"]
}
```
5. **System prompt 硬约束**：不做诊断、不推荐处方药与剂量、不解读药物相互作用、不预测疾病概率数字；不确定就直说；每个结论必须引用自己给的数据；出现红旗直接输出就医建议。`prompt_version` 入库以便回溯。

### 7.3 报告节奏

| 类型 | 何时 | 内容 |
|---|---|---|
| 每日简报 | 早 7:30（可调） | 3–5 行：昨夜睡眠/静息心率/血氧/HRV vs 基线 + 今天建议 |
| 每周周报 | 周日 20:00 | 趋势图文字化、本周亮点与风险、下周 1–2 个可执行建议、数据质量说明 |
| 异常即时 | 规则命中橙/红 | 发生了什么 + 证据 + 建议动作（是否就医） |
| 追问对话 | 随时 | 基于当次摘要包 + 工具按需拉数，回答"我这周为什么 HRV 低" |

---

## 8. 呈现层

| 端 | 方案 | 优先级 |
|---|---|---|
| iPhone | SwiftUI 原生：首页状态卡、指标趋势、报告、对话、权限与同步设置、本地通知 | P0/P1 |
| macOS | 同一个 SwiftUI 多平台 target（菜单栏 + 主窗口），看简报最顺手 | P2 |
| iPad | 复用 SwiftUI（大屏图表） | P3 |
| Apple Watch | 再看表盘/小组件只显示"今日状态 + 最近一条建议" | P3 |
| Web/PWA | 响应式只读 + 对话，安卓手机/任何浏览器都能用 | P2（安卓最省力的落法） |
| 通知 | APNs（原生 App）；Bark/Telegram/邮件（无需 App 开发） | P0 用 Bark/邮件即可 |

原则：**先让报告能到手（推送/邮件/Web），再做原生 App**，否则容易卡在签名和上架。

---

## 9. 部署、隐私与合规

**部署（单用户足够）**
- 一台 Linux 服务器，Docker Compose：`api`（FastAPI）+ `db`（Postgres 16 + TimescaleDB）+ `worker`（定时任务/报告）+ `caddy`（反代 + 自动 TLS）+ 可选 `ollama`。
- 手机经 HTTPS 上报，建议额外套 **Tailscale/WireGuard**，不裸奔公网 443。
- 备份：`pg_dump` 每日加密上传（本地或对象存储），保留 30 天。
- 资源：无本地模型 1C1G 够；跑 7B 级本地模型建议 ≥16GB 显存（或租 GPU 按小时）。

**隐私**
- 传输 TLS；落库敏感字段（ECG 波形、症状、用药）用应用层加密（`cryptography` Fernet，密钥放服务器文件权限 600 或环境变量）；Postgres 卷用 LUKS。
- 上报 LLM 前：去掉姓名/账号/设备 ID，只给年龄/性别/摘要；可在设置里选"仅本地模型，不出网"。
- 日志不落原始样本。
- 提供一键导出（JSON/CSV）与一键删除。

**合规红线**
- 全站与报告页脚固定免责声明："非医疗器械，不用于诊断或治疗决策，异常数据请以医疗机构检查为准。"
- 不对公众开放注册、不做诊疗结论、不在应用商店标题写"医生/诊断"——个人自用工具风险最低；一旦给别人用，在中国涉 NMPA、在美涉 FDA。
- 若未来要接家人数据：需额外同意书、数据隔离、不做任何个体化的诊断表述。

---

## 10. 需要你拍板的调整项

| # | 决策 | 选项 | 我的默认建议 |
|---|---|---|---|
| A | MVP 采集路径 | ① 现成 App Webhook ② 自研 iOS App ③ 先手动导出 XML | **①+③ 并行**，B 二期 |
| B | 模型策略 | ① 纯云端 API ② 纯本地开源 ③ 混合 | **③ 混合**，默认云端只发摘要包 |
| C | 服务器定位 | ① 只存+离线分析 ② 7×24 在线 + 主动推送 | **②**，否则没有"被提醒"的价值 |
| D | 报告形态 | 日报 / 周报 / 异常即时 / 追问对话 | **四个都要**，先做日报+异常 |
| E | 所在地区与主力语言 | 中国大陆 / 海外（影响指南库与可用模型） | 需你确认 |
| F | 端范围 | iPhone 必做；macOS/iPad/Web/手表/安卓 | **iPhone + Web/PWA**，macOS 第二 |
| G | 其他数据源 | 体重秤、血压计、血糖、饮食、手动症状 | 预留接口，v1 不接 |
| H | 预算与硬件 | 有无带 GPU 的机器 / 月 API 预算 | 需你确认，决定 B 选哪条 |
| I | 隐私偏好 | 能否接受摘要数据发给云端模型 | 需你确认；不接受则全本地 |
| J | 心电图波形 | 存原始波形（占空间、敏感） vs 只存分类+心率+PDF | **只存分类+特征**，波形本地留存 |

---

## 11. 里程碑

| 阶段 | 内容 | 预计 |
|---|---|---|
| M0 | 选 A：Health Auto Export 配好 → `/api/v1/ingest` 收数据 → Postgres 入库 → 一个小页面看今日原始指标 | 1–2 天 |
| M1 | 导入 export.xml 历史 → 建基线 → 规则引擎 v1（§6.2）→ 每日简报（Markdown）经 Bark/邮件送达 | 2–3 天 |
| M2 | LLM 摘要包 + 结构化输出 + RAG 指南库 → 日报/周报质量可用 | 3–5 天 |
| M3 | 异常即时推送 + 红旗固定文案 + 数据质量降级逻辑 | 2 天 |
| M4 | 自研 iOS 伴侣 App 替换 M0（HealthKit 增量 + 后台 + 离线队列） | 1–2 周 |
| M5 | 追问对话（工具调用）、macOS 菜单栏、Web/PWA、Apple Watch 小组件 | 按需 |

---

## 12. 风险清单

1. **数据稀疏/缺失** → 结论必须带 coverage，宁可说"这周没测到"。
2. **手表精度有限**：血氧、HRV、呼吸频率为消费级估算；ECG 单导联不能排除心梗。文案中每次都要注明。
3. **LLM 幻觉** → 结构化输出 + 证据字段 + 金标准回归测试 + 红旗不走模型。
4. **HealthKit 权限/后台刷新被系统掐** → 采集层要能"补传"，服务端要能容忍 24h+ 延迟。
5. **签名过期/第三方 App 停更** → A 方案是过渡，B 是终局；入站 schema 保持稳定。
6. **隐私** → 数据出境选择权必须交给用户；默认脱敏。
7. **过度焦虑** → 报告语气避免制造恐慌；异常一律给"下一步怎么做"（复测/观察/就诊），而非"你可能得了 X"。


---

## 13. v1.0 落地决策记录（用户确认）

| # | 决策项 | 最终选择 |
|---|---|---|
| A | 采集路径 | ① Health Auto Export Webhook + ③ `export.xml` 历史导入 并行；自研 iOS App 留待二期（仍为长期方向） |
| B | 模型策略 | **纯云端**（OpenAI 兼容接口，默认 DeepSeek `deepseek-chat`），网页可换 baseUrl / 模型 / Key / 温度 / max_tokens / 附加提示词，含 4 个预设 |
| C | 服务器定位 | 7×24 在线 + 定时任务 + 主动推送 |
| D | 报告形态 | 日报 + 周报 + 月报 + 异常即时推送 + 单轮「问医生」；推送只带结论与首条建议，全文在网页 |
| E | 地区语言 | 浙江杭州 / 中文（Asia/Shanghai） |
| F | 端范围 | Web 响应式为主（桌面 + 手机 + 平板浏览器），主动推送走 Bark 到 iPhone；macOS 用网页；原生 App（iOS/macOS/手表）与安卓 PWA 暂不做 |
| G | 其他数据源 | 体重/体脂/腰围等手动录入（网页），体脂秤暂未对接；血压手动录入（无血压计） |
| H | 预算 / 资源 | 云 API 按量；服务器 1C1.7G，无本地 GPU；有 Token 用量统计模块 |
| I | 隐私 | 接受摘要发给云端；只发聚合数据包，不发原始样本流、不发姓名账号 |
| J | ECG 波形 | 只存分类 + 平均心率 + 时长，不存原始波形 |

### 与初版草案的差异

1. **后端语言**：按用户要求改为 **Java 17 + Spring Boot 3.2 + JdbcTemplate + H2 文件库**（不用 Postgres/MySQL，单机 1.7GB 内存友好，启动 ~5s，常驻 ~200MB），JWT 自实现 HS256（`JwtService`）。
2. **前端**：React 18 + Vite + TypeScript 单页应用（Hash 路由 + 相对路径 API，可同时挂在 `/` 与 `/watchdoctor/`），图表为自绘 SVG，无重型图表库。
3. **模型调用**：`LlmClient` 走 `/chat/completions`，`response_format=json_object`，`extractJson` 容错去代码块；失败/未配置自动降级为**规则模板报告**（`generated_by=rule-template`），保证没有 API Key 时系统也完整可用。
4. **摘要包**（`SummaryBuilder`）：只给各指标「本期最新/中位数/最小/最大/基线/偏离%、天数」+ 睡眠夜表 + 运动 + 规则发现 + 目标可行性 + 数据质量，约几百 token；`data_quality` 明确告知缺失。
5. **RAG**：v1 未做向量库检索，权威口径压缩进系统提示词与规则；`source_refs` 字段留待 v1.1。
6. **规则引擎**：12 条规则落地（见 docs/API.md §9），基线为 28 天中位数（MAD 计算 z 值）；`COVERAGE` 改为报告中的「数据说明」而不是独立 finding。
7. **调度**：`@Scheduled` 每 30 秒检查，到点后 `job_runs(user,job,run_key)` 去重；服务器错过整点也会在恢复后补跑；日报产出的是「前一天」，周报「最近 7 天」，月报「上一个自然月」。
8. **安全**：单用户（admin）+ BCrypt；数据接入用独立 `ingestKey`（可轮换）；所有 `/api/**` 除登录与 `/api/v1/**` 外全部要求 JWT。
9. **部署**：`scripts/deploy.sh`（本机上传 + 远端 `remote-install.sh`）；systemd `appwatchdoctor.service`；Nginx 两个入口（18081 独立站点 + 80 端口 `/watchdoctor/` 路径）；服务器无 GitHub 外网，故部署不走 git clone。
10. **已知限制**：`export.xml` 导入不含睡眠与 ECG；`includeTestData` 设置项已存储但报告默认同时包含测试与真实数据；「问医生」仅单轮；Bark 推送正文为标题 + 首条建议（非完整 Markdown）。
