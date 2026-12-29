# iPhone / Apple Watch 操作与接入指南

> 目标：让 Apple Watch Series 7 的数据自动进入你自己的服务器（http://139.9.131.21/watchdoctor/ ），并开始收到每日简报与异常推送。
> 全程只需要在 iPhone 上操作，约 15 分钟。

---

## 0. 你需要先拿到两样东西

打开网页 **http://139.9.131.21/watchdoctor/** → 登录（账号 `admin`，密码见服务器 `/opt/appwatchdoctor/app.env` 的 `ADMIN_PASSWORD`）→ 进入 **配置** 页，复制：

| 名称 | 在哪复制 | 示例 |
|---|---|---|
| 上报地址 | 配置 → 数据接入 → 上报地址 | `http://139.9.131.21/watchdoctor/api/v1/ingest` |
| 接入密钥 | 配置 → 数据接入 → 接入密钥 | 40 位左右的随机字符串（`X-API-Key`） |

> 备用上报地址：`http://139.9.131.21:18081/api/v1/ingest`（需要先在华为云安全组放行 18081，否则用上面的 80 端口地址即可）。

---

## 1. Apple Watch 手表端设置（一次性）

1. **手腕检测**：iPhone「Watch」App → 我的手表 → 密码 → 开启「手腕检测」。表背保持干净、佩戴松紧适中（血氧/心率信号质量靠它）。
2. **睡眠跟踪**：iPhone「健康」App → 右下角「浏览」→ 睡眠 → 设置睡眠定时（就寝 / 起床）；手表「睡眠」App 里确认睡眠跟踪开启。**睡觉时也要戴表**，否则拿不到睡眠分期、夜间血氧、呼吸频率。
3. **血氧**：手表「血氧」App 首次打开按提示启用。之后静息和睡眠时会自动在后台测量，也可以手动点开测一次（注意：美国进口的机型该功能可能被禁用，非美版正常）。
4. **心电图 ECG**：手表「心电图」App → 把另一只手指放在数码表冠上 30 秒不动。需要年满 22 岁、地区可用。结果分类会写入健康 App（窦性心律 / 房颤 / 高心率 / 低心率 / 不确定）。
5. **心率通知**：iPhone「健康」→ 心脏 → 开启「高心率通知」「低心率通知」「心律不齐通知」；有「房颤历史」选项的话一并开启（它会产出「房颤负荷」指标）。
6. **体能训练**：跑步/力量训练时用手表「体能训练」App 开始记录，结束保存 → 心率高频采样、运动记录、VO₂max 估算都靠它。
7. **隐私权限**：iPhone「健康」→ 头像 → 隐私与安全 → 健康 → 确认「Apple Watch」的数据读取/写入都开着（后面装的 Health Auto Export 也需要在这里勾选权限）。
8. **后台刷新**：iPhone「设置」→ 通用 → 后台 App 刷新 → 确认开着；同步期间尽量关闭「低电量模式」。

---

## 2. 路线 A（推荐）：Health Auto Export 自动推送

**App**：App Store 搜 `Health Auto Export`（图标是心形+导出箭头的健康数据导出工具）。
它可以把 HealthKit 数据按计划 POST 到我们的接口。自动化（Automations）属于它的 Pro 内购功能（以 App 内显示为准）。

### 2.1 第一步：授权
打开 App → 允许访问健康数据 → **全部打开**（心率、HRV、静息心率、血氧、呼吸、睡眠分析、步数、活动能量、距离、锻炼、体重、体脂等）。

### 2.2 第二步：新建「健康指标」自动化
App 底部 **Automations → 右上角 +**：

| 配置项 | 填什么 |
|---|---|
| Name | `WatchDoctor Metrics` |
| Automation Type | `REST API` |
| Export Format | `JSON` |
| Export Version | `2`（如果界面有） |
| Data | `Health Metrics`（勾选需要的指标，建议全选） |
| Date Range | `Since Last Sync`（增量，最省流量） |
| Summarize / Aggregate | **开**，粒度选 `Days`（按天汇总） |
| URL | `http://139.9.131.21/watchdoctor/api/v1/ingest` |
| Method | `POST` |
| Headers | 添加 `X-API-Key` = 配置页复制的接入密钥 |

保存后设置触发频率：**每 1–2 小时**（实测设成半天才推一次会导致异常提醒滞后；iOS 可能推迟，但频率高一些最终都能补上）。之后会持续自动上报。

### 2.3 第三步：再建一个「运动记录」自动化
同样 `REST API` / `JSON` / Version 2，但 **Data 选 `Workouts`**，URL、Header 完全一样。
只有这一个自动化打开时，运动记录（名称、时长、距离、活动能量、平均/最高心率）才会进来。

### 2.4 第四步（可选）：心电图自动化
再建一个自动化，Data 选 `ECG`（有的版本叫 Heart Rhythm / Electrocardiogram），URL/Header 相同。
这样就能拿到手表上手动测的 ECG 分类（如「心房颤动」）→ 触发系统红色级提醒。

### 2.5 可选设置
- 关闭 `Include Workout Metrics` / 路由（route）等大字段：系统不需要 GPS 轨迹，能显著减小报文。
- 如果你想看更细的心率点，可以把 Summarize 关掉（原始粒度），代价是报文大、耗电多，一般没必要。

### 2.6 验证
1. 在 App 里手动点一次该自动化的「Run / 立即运行」。
2. 打开网页 → **历史数据 → 接入日志**，应出现一条 `hae:WatchDoctor Metrics | 样本 N | ok`。
3. **概览** 的指标卡、**趋势** 里应出现数据。

> ⚠️ iOS 的限制（不是 bug）：
> - **手机必须解锁**，App 才能读取健康数据；锁屏时后台任务可能被推迟。
> - 系统不保证准点执行，晚几十分钟是常态；只要最终报上来，系统会自动去重（同一指标同一时间戳算一条）。
> - 低电量模式会进一步延后；建议睡前解锁一次手机让它跑一次。
> - 如果 App 报网络错误，先确认手机浏览器能打开 `http://139.9.131.21/watchdoctor/api/v1/ping` 看到 `"ok":true`。

---

## 3. 路线 B（免费、手动/定时）：iPhone 快捷指令

不想买 App 的自动化，可以用系统自带的**快捷指令**：

1. 打开「快捷指令」→ 新建快捷指令，命名为「WatchDoctor 同步」。
2. 添加动作 **「查找健康样本」**（Find Health Samples），逐个指标添加并取样：
   - 类型：静息心率 → 取「最近 1 个」→ 值
   - 再重复添加：心率变异性、血氧、体重、体脂率、步数（求和）等
3. 添加 **「文本」** 动作，拼出如下 JSON（数值用上一步的变量插入）：
   ```json
   {"samples":[
     {"metric":"resting_heart_rate","value":58},
     {"metric":"hrv_sdnn","value":47},
     {"metric":"oxygen_saturation","value":97},
     {"metric":"weight_kg","value":71.8},
     {"metric":"step_count","value":8342}
   ]}
   ```
   `metric` 可以用系统规范名：`resting_heart_rate` `hrv_sdnn` `oxygen_saturation` `respiratory_rate` `step_count` `weight_kg` `body_fat_pct` `heart_rate` `vo2_max` `active_energy` `distance_km` `sleep_asleep_min` …
4. 添加 **「获取 URL 内容」**（Get Contents of URL）：
   - URL：`http://139.9.131.21/watchdoctor/api/v1/ingest?key=你的接入密钥`
   - 方法：`POST`；请求体：`文件 / 文本` → 选上一步的「文本」
   - 头部：`Content-Type: application/json`
5. 自动化（底部「自动化」标签 → 新建个人自动化）→ 选「特定时间」比如每天 08:00 → 添加操作「运行快捷指令 → WatchDoctor 同步」。

缺点：快捷指令能取的指标比 Health Auto Export 少、不带睡眠/ECG、后台执行偶尔会被系统跳过。**只建议当过渡方案**，长期还是用路线 A。

---

## 4. 路线 C：导入历史数据（`export.xml` / `导出.xml`）

真实导出文件约 **1.2 GB（270 万条记录、2021-10 至今）**，**不要用网页上传**：Nginx 限制 500MB，浏览器传 1GB+ 也容易超时。正确做法是分块传到服务器，再在服务器后台导入。

### 4.1 在 Mac 上后台分块上传（可断点续传、带校验）

```bash
# 仓库根目录；建议 nohup 后台跑，慢网也行（自动 gzip，1.2GB → 约 42MB，再切成 24MB 分块）
nohup ./scripts/upload-export.sh "/Users/weimeng/Downloads/apple_health_export/导出.xml" > /tmp/awd-upload.log 2>&1 &
tail -f /tmp/awd-upload.log     # 看进度；断了就重跑同一条命令，已传好的块会自动跳过
```

脚本会：gzip → 分块 → 逐块 scp（失败重试 8 次，每块记录 sha256，重跑自动跳过已成功的块）→ 服务器上按大小 + sha256 校验合并 → 解压成 `/opt/appwatchdoctor/import/export.xml.gz`（保留压缩包，导入时在线解压）。

### 4.2 服务器后台导入

在服务器上（或本机 ssh）以后台方式调用管理接口，**导入 `export.xml.gz` 是流式读取，约 45 秒完成 267 万条样本**：

```bash
ssh root@139.9.131.21
TOKEN=<登录网页后 localStorage 里的 token，或 curl 调 /api/auth/login 取>
nohup bash -c 'curl -s --max-time 7200 -X POST \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d "{\"path\":\"/opt/appwatchdoctor/import/export.xml.gz\",\"replace\":true}" \
  http://127.0.0.1:18080/api/admin/import-xml-path' > /opt/appwatchdoctor/logs/import-result.json 2>&1 &
tail -f /opt/appwatchdoctor/logs/app.log | grep "xml import"
```

- `replace:true`：先清掉上一次 XML 导入的数据再导（**不影响** HAE 实时推送的数据），可反复重跑
- 进度日志：`grep "xml import" /opt/appwatchdoctor/logs/app.log`（每 20 万条记录一行，结束时给出样本/睡眠/运动/耗时）
- 返回示例：`{"samples":2671988,"workouts":226,"sleep":65,"skipped":24370,"records":2699941,"daysEvaluated":121,"seconds":45}`

### 4.3 导入内容与口径

| 内容 | 处理方式 |
|---|---|
| 数量型指标（心率 55.6 万、步数 30 万、活动能量 61.7 万、HRV、血氧、呼吸频率、静息心率、VO₂max、距离、爬楼、锻炼分钟、站立、步行速度/步幅/不对称性、楼梯速度、体力活动强度…） | 全部导入，`source=xml`；血氧/体脂 0.97 这类比例自动 ×100，lb/mi/m 自动换算 |
| **累计型指标**（步数、活动能量、基础能量、距离、骑行距离、锻炼分钟、爬楼、站立、正念） | 按 `(日期, 来源)` 分别求和，再取各来源最大值 —— 避免 iPhone 与 Apple Watch 重复计数，也避免与 HAE 的每日汇总重复；`Apple Watch` 来源标 `xml:watch`，其他标 `xml:other` |
| **睡眠分期**（watchOS 9+ 的 Core/Deep/REM/Awake） | 按夜晚聚合为 `sleep_sessions`（source=xml）；**实际睡眠 < 90 分钟的夜晚/小睡会被忽略**（避免 "In Bed only" 或零星片段污染基线）。当前导出里 65 个有效夜晚（2026 年 9–12 月为主） |
| 运动 Workout（226 条） | 名称/起止/时长/距离/能量导入 |
| 心电波形 CSV（`electrocardiograms/*.csv`）、`export_cda.xml`、其他类别记录 | **不导入**（单导联 ECG 波形不入库；ECG 分类走 HAE 的 ECG 自动化） |
| 重复导入 | 幂等：`(metric, 时间, source)` 唯一键覆盖写；`replace:true` 可整批替换 |

### 4.4 导完之后

- 规则引擎会自动对**最近 120 天**重算（其余历史只作为基线数据），所以历史走势图/基线立刻可用
- 演示数据（test=true）已被清除；如需再看演示效果，可在配置页重新生成并随时清除（但会与真实数据混合，看完记得清）
- 演示期创建的 2 个目标（体重 69 / 体脂 16.5）还在，真实数据里几乎没有体重/体脂记录，所以显示「数据不足」→ 在「目标」页删掉或改成你的真实目标即可

## 5. 日常使用：你会收到什么

| 推送 | 默认时间 | 内容 |
|---|---|---|
| 每日简报 | 每天 07:30 | 状态 + 一句话结论 + 首条建议（全文点开网页看） |
| 每周报告 | 周日 20:00 | 近 7 天趋势、亮点与风险、下周建议 |
| 每月报告 | 每月 1 日 09:00 | 上月整体变化（体重、HRV、睡眠、运动量） |
| 异常即时推送 | 触发即刻 | 规则命中橙/红，如「夜间血氧最低 88%」「心电图提示心房颤动」「静息心率 >100」等，同一事件只推一次 |

**推送设置**：网页 → 配置 → iPhone 推送（Bark）→ 点「发送测试推送」，手机 Bark App 应立刻收到；不想要 Bark 时把「启用推送」改为关闭即可（报告仍会在网页生成）。
**时间设置**：网页 → 配置 → 报告与推送时间，可改每天/每周/每月的时间、周几、几号，以及是否开启异常即时推送。

**日常手动记录**（体重秤不常用时）：网页 → 历史数据 → 手动记录 → 指标可下拉选也可**直接输入自定义名**（如 `腹肌个数`）+ 数值 + 时间 → 记录。新指标会自动出现在趋势/目标下拉里；体重目标与趋势随之更新。

**目标**：网页 → 目标 → 新建目标（指标、目标值、目标日期）→ 系统会给出「按当前趋势可达 / 可达成 / 偏激进 / 不现实 / 数据不足」以及所需速度与健康上限。

---

## 5.1 瘦腰计划推送（免登录打卡）

- 每天两条 Bark：**07:00 时刻表**（「🌅 12-29 周二 · 今日瘦腰计划」）和 **18:30 今日训练**（「🏋️ 今日训练 · 全身力量 A + 快走 20 分钟」），时间可在 配置 → 报告与推送时间 改。
- **点通知**直接打开今日计划页（链接自带当日签名令牌 `#/plan?k=...`，无需登录），里面：腰围目标 + 记录腰围、今日训练逐项打卡、时刻表逐项打卡、完成进度。
- 令牌每天更换，昨天/今天的链接都有效（次日宽限 1 天），过期会提示用最新推送。
- 也可登录网页 → 侧边栏 **🌱 瘦腰计划** 打开同一页面；配置页可一键「立即推送今日时刻表 / 今日训练」。
- 计划内容、饮食与训练细节见 [`docs/WAIST_PLAN.md`](docs/WAIST_PLAN.md)。

## 6. 常见问题

| 现象 | 排查 |
|---|---|
| 接入日志没有记录 | 检查自动化是否启用/是否手动点过 Run；手机浏览器打开 `http://139.9.131.21/watchdoctor/api/v1/ping` 看是否 `"ok":true` |
| 返回 401 invalid api key | 配置页复制错了；或你点过「轮换」密钥，需要回 App 更新 Header |
| 返回 400 invalid json | 自动化格式要选 JSON；不要勾选 CSV |
| 有数据但趋势图是空的 | 看时间范围是否选对；新接入没有历史可先走路线 C 导入 `export.xml` |
| 没有 ECG / 睡眠 | 分别给 HAE 建 Workouts、ECG 自动化；睡眠需要戴表入睡 |
| 报告只有模板文字、没有大模型解读 | 配置 → 大模型 → 填 API Key（DeepSeek 等）→ 保存 → 报告页点「生成今日日报」 |
| 后台自动上报不准点 / 一天只来一两次 | iOS 限制 + HAE 自动化频率。**建议把自动化频率设为每 1–2 小时**；保持后台刷新、睡前解锁手机一次。可在「历史数据 → 接入日志」看每次上报时间与条数 |
| 感觉没收到推送 | ① 概览 →「最近推送」看状态（`sent` = Bark 接口已受理，`failed` 后面有原因）；② 打开 Bark App →「历史消息」，我们带 `isArchive=1`，所有已送达通知都在里面，可在 App 里看到是否被系统拦截；③ iPhone 设置 → 通知 → Bark 允许通知、关闭专注模式；④ 推送内容：每天 1 条日报（07:30）+ 周报/月报 + 仅当规则命中**橙/红**时的异常即时推送，绿色/黄色不会推送 |
| 点了通知没反应 | 配置 → 推送 →「点击跳转链接」填 `http://139.9.131.21/watchdoctor/`（已默认帮你填好），Bark 会带 `url` 参数，点通知即可打开网页 |
| 日报只推昨天，今天的数据呢 | 设计如此：日报在次日 07:30 汇总前一日；当天随时可在「报告」页点「生成今日日报」并勾选「生成后推送到 iPhone」，或打开已有报告点「推送到 iPhone」 |
| 网页打不开 | 用 80 端口入口 `http://139.9.131.21/watchdoctor/`；18081 需要在华为云安全组放行 |
