# Apple Watch 医生（appWatchDoctor）

> 把 Apple Watch Series 7 → iPhone「健康」里的数据，持续汇聚到你自己的服务器，用**个人基线 + 确定性规则 + 云端医疗大模型**生成每日 / 每周 / 每月健康简报，并通过 Bark 主动推送到 iPhone。

- **在线访问（已部署）**：http://139.9.131.21/watchdoctor/ （主入口，走 80 端口）
- 备用入口：`http://139.9.131.21:18081/`（需在华为云安全组放行 18081 端口，当前外网不通）
- 登录账号：`admin`，初始密码由首次部署随机生成，写在服务器的 `/opt/appwatchdoctor/app.env`（`ADMIN_PASSWORD=`）
- iOS 端接入步骤：见根目录 **[IPHONE_APPLE_WATCH_GUIDE.md](./IPHONE_APPLE_WATCH_GUIDE.md)**
- 设计文档：**[DESIGN.md](./DESIGN.md)** · 部署运维：**[docs/DEPLOYMENT.md](./docs/DEPLOYMENT.md)** · 接口说明：**[docs/API.md](./docs/API.md)**

> ⚠️ 本系统是个人健康管理工具，**不是医疗器械，不提供诊断或治疗建议**。出现异常数据请以医院检查为准；胸痛、晕厥、明显气促等情况请立即就医。

---

## 它能做什么

| 模块 | 说明 |
|---|---|
| 数据汇入 | `POST /api/v1/ingest` 接收 Health Auto Export 的 REST API 推送（也兼容简化 JSON / 快捷指令）；`POST /api/v1/ingest/xml` / 服务端 `/api/admin/import-xml-path` 导入「健康」App 导出的 `export.xml` 历史数据（含睡眠分期；累计型指标按来源去重求和） |
| 个人基线 | 每项指标算 28 天滚动中位数 + MAD，衡量「和自己的身体比」偏离了多少 |
| 规则引擎 | 静息心率升高/过高、HRV 骤降、夜间血氧过低/趋势下降、呼吸频率升高、睡眠不足、房颤 ECG、房颤负荷、训练负荷骤增（ACWR）、VO₂max 下降、体重突变、数据缺失提示 |
| 大模型解读 | 只吃压缩后的「数据包」（几百 token），输出结构化 JSON → 渲染成 Markdown 报告；不发送原始样本流；模型/Key/温度/附加提示词都在网页配置 |
| 推送 | Bark 推 iPhone：每日简报（默认 07:30）、周报（周日 20:00）、月报（每月 1 日 09:00）、橙/红级异常即时推送；全部可在网页改时间或关闭 |
| **瘦腰计划** | 12 周瘦腰/腹肌计划：每日时刻表（9–10 项）+ 7 天训练轮换（15–25 分钟/天）+ 打卡进度 + 腰围记录与目标；每天 07:00 时刻表、18:30 训练两条 Bark 推送；**免登录打卡页** `#/plan?k=<每日令牌>`，点通知即开、逐项点 ✓ |
| 目标与可行性 | 指标可**下拉选择或直接手输**（体重 / 腰围 / 自定指标如「腹肌个数」），设目标值与日期；用历史趋势做线性回归预测到期值，给出 按趋势可达 / 可达成 / 偏激进 / 不现实 / 数据不足 的判断和健康速度上限 |
| 手动测量 | 手动录入体重、体脂率、腰围、血糖、血压，或**任意自定义指标**（如「腹肌个数」），可指定时间；新指标自动进入指标目录，参与趋势、目标与规则计算 |
| Token 统计 | 每次大模型调用的输入/输出 token、耗时、成败入库，按天 / 用途 / 模型汇总 |
| 测试数据 | 一键生成 90 天「28 岁男性、175cm、72–74kg」演示数据（标记为 test），可一键清除，不影响真实数据 |
| 安全 | 登录 JWT（HS256，30 天）、BCrypt 密码、数据入口独立 API Key、Nginx 反代、数据只存自己服务器 |

## 页面

- **概览**：最新报告结论条、8 项关键指标卡（数值 / 基线偏离 / 14 天迷你曲线）、近期需留意、目标进度、昨晚睡眠、最近推送、运动、ECG
- **瘦腰计划**：今日进度、腰围目标与趋势、今日训练逐项打卡、时刻表逐项打卡、近 7 天统计、12 周进阶与提示（免登录也可用）
- **趋势**：任意指标 7/30/90/180/365 天折线（自带 SVG 图表、悬浮查看），区间中位数/最低/最高 + 每日明细
- **报告**：日报/周报/月报列表 + Markdown 详情；可「立即生成」「生成并推送」，详情页可对任意报告点「推送到 iPhone」；推送带点击跳转链接（配置 → 点击跳转链接）；未配置大模型时自动退化为规则模板版
- **目标**：目标列表、进度、可行性结论、所需速度 vs 健康上限、历史曲线 vs 目标线；可新建/编辑/完成/取消/删除
- **问医生**：基于最近 7 天数据包的自由问答（需配置大模型）
- **历史数据**：手动记录、原始样本、睡眠、运动、心电图、规则发现、接入日志
- **配置**：个人资料、Bark 推送与测试、报告时间计划、大模型（含 DeepSeek / 通义千问 / Kimi / OpenRouter 预设）、数据接入地址与密钥轮换、`export.xml` 导入、Token 统计、测试数据、修改密码

## 架构

```
Apple Watch Series 7 ──(蓝牙)──► iPhone 健康数据库 (HealthKit)
                                        │
                     ┌──────────────────┴───────────────────┐
                     │ Health Auto Export（REST API 自动化）  │ 或 快捷指令 / export.xml
                     │  每小时/每天 POST JSON，X-API-Key 鉴权 │
                     └──────────────────┬───────────────────┘
                                        ▼
                     Nginx :80 /watchdoctor/  或  :18081
                       ├── 静态前端（React 构建产物 /opt/appwatchdoctor/web）
                       └── /api → 127.0.0.1:18080  Spring Boot 3 (Java 17)
                                        │
             ┌──────────────────────────┼───────────────────────────┐
             ▼                          ▼                           ▼
      H2 文件数据库             规则引擎（个人基线）         云端大模型（OpenAI 兼容）
      raw_samples / sleep /     RHR·HRV·SpO2·RR·睡眠·ECG    只收摘要包 → 输出 JSON →
      workouts / ecg /          ACWR·VO2max·体重…            Markdown 报告 + Token 记账
      findings / reports /             │
      goals / alerts / usage           │
             │                         ▼
             │               定时任务（每 30s 检查）→ 日报/周报/月报 / 异常即时
             │                         │
             └────────────► Bark → iPhone 通知栏 🟢🟡🟠🔴 + 网页查看完整解读
```

## 目录结构

```
app-watch-doctor/
├── README.md                     ← 本文件
├── IPHONE_APPLE_WATCH_GUIDE.md   ← iPhone / Apple Watch 操作与接入说明（必读）
├── DESIGN.md                     ← 系统设计文档（v1.0，含决策记录）
├── docs/
│   ├── DEPLOYMENT.md             ← 服务器部署、Nginx、systemd、备份、升级
│   ├── WAIST_PLAN.md             ← 瘦腰/腹肌 12 周计划（时刻表、训练轮换、饮食、免登录页说明）
│   └── API.md                    ← 后端接口清单与示例
├── backend/                      ← Java 17 + Spring Boot 3 后端（Maven 项目，见 backend/README.md）
├── frontend/                     ← React 18 + Vite + TypeScript 前端（见 frontend/README.md）
├── deploy/                       ← systemd unit、Nginx 站点配置
└── scripts/
    ├── deploy.sh                 ← 本机一键上传并部署
    ├── remote-install.sh         ← 服务器端安装/升级脚本（幂等）
    └── upload-export.sh          ← 1GB+ 的 export.xml 分块压缩上传（断点续传 + sha256 校验）
```

## 本地/服务器部署一图流

```bash
# 在本地仓库根目录（需要能 ssh root@<服务器> 免密登录）
./scripts/deploy.sh
```

脚本会：上传源码到服务器 → 用 Maven（阿里云镜像）构建后端 jar → 用 npm（npmmirror）构建前端 → 安装 systemd 服务 → 配置 Nginx（18081 独立站点 + 80 端口 `/watchdoctor/` 路径）→ 放行 ufw 端口 → 健康检查。

首次运行会在服务器生成 `/opt/appwatchdoctor/app.env`（含随机管理员密码、JWT 密钥）。

## 关键配置（都在网页「配置」页）

| 配置 | 默认 | 说明 |
|---|---|---|
| 每日简报 | 开 · 07:30 | 生成前一天的日报并推送 |
| 周报 | 开 · 周日 20:00 | 最近 7 天 |
| 月报 | 开 · 每月 1 日 09:00 | 上一个自然月 |
| 异常即时推送 | 开 | 规则命中橙/红（如夜间血氧 <90%、房颤 ECG）立刻推送，同一事件只推一次 |
| Bark | 服务器 `app.env` 的 `BARK_BASE_URL`（或配置页直接填） | 地址形如 `https://api.day.app/<你的key>`，可随时更换或关闭 |
| 大模型 | `https://api.deepseek.com/v1` · `deepseek-chat` | OpenAI 兼容；**需要自己填 API Key**，未填时报告自动用规则模板 |
| 数据接入密钥 | 首次启动随机生成 | Health Auto Export 的 `X-API-Key` 请求头填这个 |

## Apple Watch Series 7 能采什么（摘要）

✅ 心率（后台稀疏 + 运动高频）、静息心率、步行平均心率、HRV(SDNN)、心率恢复、**单导联 ECG**（手动 30 秒）、**血氧 SpO₂**（夜间 + 手动）、呼吸频率（睡眠推算）、睡眠分期、房颤负荷/心律不齐通知、VO₂max、步数/距离/爬楼/活动能量/锻炼分钟、Workout 记录、环境噪音。

❌ S7 没有：手腕皮温/排卵估算（S8+）、血压/高血压通知（S9+）、睡眠呼吸暂停通知（S9/Ultra 2+）、双指互点。

细节与数据格式见 [IPHONE_APPLE_WATCH_GUIDE.md](./IPHONE_APPLE_WATCH_GUIDE.md)。

## 路线图（未做）

- 「问医生」接入近期报告与目标做多轮对话（当前为单轮问答）
- 每日简报的 LLM 版正文推送到 Bark（当前推送只带标题 + 首条建议，全文在网页）
- 体重体脂数据的体脂秤 App 直接导出接入
- HTTPS（需要域名）与 18081 端口安全组放行
