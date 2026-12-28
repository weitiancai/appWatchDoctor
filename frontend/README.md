# frontend — Apple Watch Doctor 网页端

React 18 · TypeScript · Vite 5 · react-router-dom（HashRouter）· marked（Markdown 渲染）。图表为自绘 SVG（`src/components/Chart.tsx`：Sparkline / LineChart / Bars / Progress），无 ECharts 等重型依赖。

## 开发与构建

```bash
npm install --registry=https://registry.npmmirror.com
npm run dev        # http://localhost:5173 ，/api 代理到 127.0.0.1:18080
npm run build      # 产物在 dist/（base './'，相对路径）
```

服务器上由 `scripts/remote-install.sh` 自动构建，并把 `dist/*` 拷到 `/opt/appwatchdoctor/web/`，Nginx 直接托管。

## 两个路径都能跑

- `http://<ip>:18081/` → 根路径
- `http://<ip>/watchdoctor/` → 子路径

实现方式：`vite.config.ts` 里 `base: './'`；`src/api.ts` 用 `new URL('api', document.baseURI)` 计算 API 前缀；路由使用 Hash（`#/dashboard`），不需要服务端 history fallback。

## 目录

```
src/
├── main.tsx / App.tsx        # 入口、HashRouter、登录态、侧边栏布局
├── api.ts                    # fetch 封装（JWT、401 自动回登录页）、格式化工具
├── labels.ts                 # 指标中文名/单位/精度、趋势指标列表、手动指标、周几
├── styles.css                # 全部样式（CSS 变量、卡片、响应式断点 1100/900/560）
├── components/Chart.tsx      # Sparkline / LineChart（hover tooltip、目标线、基线）/ Bars / Progress
└── pages/
    ├── Login.tsx             # 登录
    ├── Dashboard.tsx         # 概览：状态条、8 张指标卡、发现、目标、睡眠、推送、运动、ECG
    ├── Trends.tsx            # 趋势：指标+区间选择、折线、统计、每日明细表
    ├── Reports.tsx           # 报告列表 + Markdown 详情、立即生成（可选同时推送）
    ├── Goals.tsx             # 目标列表、可行性评估、曲线、新建/编辑/完成/取消/删除
    ├── Ask.tsx               # 问医生（单轮问答）
    ├── History.tsx           # 手动记录 / 原始样本 / 睡眠 / 运动 / ECG / 规则发现 / 接入日志
    └── Settings.tsx          # 个人资料、Bark、报告计划、大模型、接入与密钥、export.xml 上传、Token 用量、测试数据、改密
```

## 约定

- 接口返回的 JDBC 行统一为小写 key、时间为字符串（`Json.row`）
- 指标卡状态：当天有对应规则命中 → `watch`/`warn`；否则仅对静息心率/HRV/血氧/呼吸频率按基线偏离 ±15% 兜底
- 未配置大模型时界面完全正常（报告显示「规则模板」），「问医生」会提示去配置 Key
- 修改后运行 `./scripts/deploy.sh` 重新构建并部署
