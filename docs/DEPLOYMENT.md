# 部署与运维

## 1. 目标服务器

| 项 | 值 |
|---|---|
| 主机 | `root@139.9.131.21`（华为云 ECS，Ubuntu 24.04 x86_64，1 vCPU / 1.7GB 内存 / 40GB 盘） |
| 应用目录 | `/opt/appwatchdoctor/` |
| 运行用户 | root（systemd 服务 `appwatchdoctor`） |
| 后端端口 | `127.0.0.1:18080`（仅本机监听，由 Nginx 反代） |
| 前端 | 静态文件 `/opt/appwatchdoctor/web/`，Nginx 直接服务 |
| 对外入口 | `http://139.9.131.21/watchdoctor/`（80 端口，已通）；`http://139.9.131.21:18081/`（Nginx 已配，但华为云安全组未放行 18081，外网超时） |
| 数据库 | H2 2.2 文件库 `/opt/appwatchdoctor/data/watchdoctor.mv.db`（无需 MySQL） |
| 日志 | `/opt/appwatchdoctor/logs/app.log` + `journalctl -u appwatchdoctor` |

目录：

```
/opt/appwatchdoctor/
├── app/appwatchdoctor.jar      # Spring Boot 可执行 jar（-Xmx384m）
├── web/                        # 前端构建产物（index.html + assets/）
├── data/                       # H2 数据库 + jwt.secret
├── logs/app.log                # 应用日志
├── app.env                     # 环境变量（含管理员初始密码、JWT 密钥），chmod 600
└── src/                        # 上传的源码 + deploy/ + scripts/
```

## 2. 依赖与镜像（服务器端）

`scripts/remote-install.sh` 会自动检查并安装：

| 依赖 | 装了什么 | 来源 |
|---|---|---|
| OpenJDK 17 (headless) + Maven | `apt-get install openjdk-17-jdk-headless maven` | Ubuntu 源（服务器本地是华为云镜像 `repo.huaweicloud.com`） |
| Node.js 22 / npm | 服务器已有 | — |
| Nginx 1.24 | 服务器已有 | — |
| Maven 仓库 | `~/.m2/settings.xml` 指向 `https://maven.aliyun.com/repository/public` | 阿里云镜像 |
| npm 依赖 | `npm install --registry=https://registry.npmmirror.com` | 淘宝镜像 |

> 服务器访问 GitHub 不通（curl 超时），所以部署不走 GitHub clone，而是本机打包上传；服务器只用于运行与构建。

## 3. 首次部署 / 升级

本机仓库根目录：

```bash
./scripts/deploy.sh            # 默认 HOST=root@139.9.131.21
# 或指定：HOST=root@x.x.x.x ./scripts/deploy.sh
```

流程：`tar` 打包 backend/frontend/deploy/scripts → ssh 解到 `/opt/appwatchdoctor/src` → 远端执行 `scripts/remote-install.sh`：
1. 缺啥装啥（java/mvn/nginx/node）
2. `mvn -B -q -DskipTests package` → 拷贝 jar 到 `app/`
3. `npm install && npm run build` → 拷贝 `dist/*` 到 `web/`
4. 首次生成 `app.env`（随机 `ADMIN_PASSWORD`、`JWT_SECRET`）
5. 写 `/etc/systemd/system/appwatchdoctor.service` → `systemctl restart appwatchdoctor`
6. 写 `/etc/nginx/sites-available/appwatchdoctor.conf`（18081 站点）并在 `/etc/nginx/sites-enabled/default` 的 `server{}` 末尾插入 `/watchdoctor/` 两个 location → `nginx -t && systemctl reload nginx`
7. `ufw allow 18081/tcp`
8. 轮询 `http://127.0.0.1:18080/api/v1/ping`，打印管理员密码

查看管理员密码：

```bash
ssh root@139.9.131.21 "grep ADMIN_PASSWORD /opt/appwatchdoctor/app.env"
```

## 4. 环境变量（`/opt/appwatchdoctor/app.env`）

| 变量 | 说明 |
|---|---|
| `SERVER_PORT` | 后端监听端口，默认 18080 |
| `WATCHDOCTOR_DATA_DIR` | H2 文件与 jwt.secret 所在目录 `/opt/appwatchdoctor/data` |
| `ADMIN_USERNAME` / `ADMIN_PASSWORD` | 首次启动创建的管理员账号密码（之后改密在网页「配置 → 登录密码」） |
| `JWT_SECRET` | 登录令牌签名密钥（留空会自动生成并写入 data/jwt.secret） |
| `SCHEDULER_ENABLED` | `true` 开启日报/周报/月报/异常推送定时器 |
| `BARK_BASE_URL` | 首次启动写入的默认 Bark 地址（之后以网页配置为准） |
| `LLM_API_KEY` | 可选：首次启动写入数据库的默认大模型 Key（之后以网页配置为准） |
| `TZ` | `Asia/Shanghai` |

## 5. Nginx 配置

**站点 1**：`/etc/nginx/sites-available/appwatchdoctor.conf` → `sites-enabled/`，监听 `18081`，`root /opt/appwatchdoctor/web`，`/api/` 反代到 `127.0.0.1:18080`，`client_max_body_size 500m`（给 `export.xml` 上传）。

**站点 2**：`/etc/nginx/sites-enabled/default`（80 端口）里追加：

```nginx
location = /watchdoctor { return 301 /watchdoctor/; }
location /watchdoctor/api/ {
    proxy_pass http://127.0.0.1:18080/api/;
    proxy_http_version 1.1;
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_read_timeout 300s;
    proxy_send_timeout 300s;
    proxy_request_buffering off;
}
location /watchdoctor/ {
    alias /opt/appwatchdoctor/web/;
    try_files $uri /watchdoctor/index.html;
}
```

前端用相对路径 + Hash 路由，因此同一份构建产物在 `/`（18081）和 `/watchdoctor/`（80）都能跑：
`API_BASE = new URL('api', document.baseURI)`。

> 想放开 18081：华为云控制台 → 安全组 → 入方向 → 添加 TCP 18081。不放行也不影响使用，用 `/watchdoctor/` 即可。

## 6. 常用运维命令

```bash
systemctl status appwatchdoctor          # 状态
systemctl restart appwatchdoctor         # 重启
journalctl -u appwatchdoctor -n 100 -f   # 实时日志
tail -f /opt/appwatchdoctor/logs/app.log
nginx -t && systemctl reload nginx       # 改 nginx 后
curl -s http://127.0.0.1:18080/api/v1/ping
```

## 7. 备份与恢复

H2 是单文件库，停服务拷贝即可（每日一次 cron 足够）：

```bash
systemctl stop appwatchdoctor
cp /opt/appwatchdoctor/data/watchdoctor.mv.db /root/backup/watchdoctor-$(date +%F).mv.db
systemctl start appwatchdoctor
```

不停机热备可使用 H2 的 `SCRIPT TO`，或接受每天一次秒级停机。恢复：把备份文件放回 `data/` 并重启，**不要**放 `watchdoctor.lock.db`。

## 7.1 大文件导入（export.xml，1GB+）

```bash
# 本机：gzip + 分块 + 重试 + sha256 校验，产物在服务器 /opt/appwatchdoctor/import/export.xml.gz
nohup ./scripts/upload-export.sh "/path/to/导出.xml" > /tmp/awd-upload.log 2>&1 &

# 服务器：后台流式导入（约 45 秒 / 267 万条）；replace=true 会先清掉上次 xml 导入的数据
ssh root@139.9.131.21
nohup bash -c 'curl -s --max-time 7200 -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d "{\"path\":\"/opt/appwatchdoctor/import/export.xml.gz\",\"replace\":true}" \
  http://127.0.0.1:18080/api/admin/import-xml-path' > /opt/appwatchdoctor/logs/import-result.json 2>&1 &
```

- 导入后 H2 库约 1.4GB（270 万行样本）；磁盘 29GB 富余，可随时删掉 `import/export.xml*` 释放空间（导入不依赖它）
- 目录白名单：接口只接受 `/opt/appwatchdoctor/import/` 下的路径（`WATCHDOCTOR_IMPORT_DIR` 可改）
- 进度：`grep "xml import" /opt/appwatchdoctor/logs/app.log`

## 8. 安全建议

- 立刻在网页「配置 → 登录密码」改掉初始密码
- `/opt/appwatchdoctor/app.env` 权限 600，含 JWT 密钥与初始密码
- 目前对外是 HTTP（无域名/证书）；数据里包含健康隐私，长期建议配域名 + HTTPS（Caddy / Nginx + Let's Encrypt），并把接入密钥与登录密码当作敏感信息保管
- 数据接入密钥可在「配置 → 数据接入 → 轮换」一键更换（换完记得去 Health Auto Export 改 Header）
- 不要把 `app.env`、`data/`、日志提交到 Git（`.gitignore` 已忽略）

## 9. 故障排查

| 现象 | 排查 |
|---|---|
| 服务起不来 | `tail -40 /opt/appwatchdoctor/logs/app.log`；最常见是 H2 `schema.sql` 语法或磁盘满 |
| 502 | 后端没起：`systemctl status appwatchdoctor` |
| 页面 404 / 白屏 | `/opt/appwatchdoctor/web/index.html` 是否存在；`nginx -t` |
| 网页能开但接口 401 | 登录过期，重新登录；或 JWT 密钥变了（data/jwt.secret 被删） |
| 定时报告没推送 | 配置页确认「报告计划」开启、Bark 启用；看「最近推送」状态；服务器时区 CST |
| 内存不足 | 服务限制 `-Xmx384m`，实测常驻 ~150–250MB；1.7GB 机器够用 |
