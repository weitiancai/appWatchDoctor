#!/usr/bin/env bash
# Server-side installer for appWatchDoctor.
# Runs on the target Linux host (Ubuntu 24.04). Expects sources uploaded to /opt/appwatchdoctor/src.
# Idempotent: safe to re-run for upgrades.
set -euo pipefail

DIR=/opt/appwatchdoctor
SRC=$DIR/src

echo "== [1/6] install build/runtime dependencies (only if missing) =="
export DEBIAN_FRONTEND=noninteractive
if ! command -v java >/dev/null 2>&1 || ! command -v mvn >/dev/null 2>&1; then
  apt-get update -y
  apt-get install -y openjdk-17-jdk-headless maven
fi
command -v nginx >/dev/null 2>&1 || { apt-get update -y && apt-get install -y nginx; }
command -v node >/dev/null 2>&1 || { apt-get update -y && apt-get install -y nodejs npm; }

mkdir -p "$DIR"/{app,data,logs,web,src}

echo "== [2/6] build backend (maven, aliyun mirror) =="
mkdir -p /root/.m2
if [ ! -f /root/.m2/settings.xml ]; then
  cat > /root/.m2/settings.xml <<'EOF'
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
  <mirrors>
    <mirror>
      <id>aliyun</id>
      <mirrorOf>central</mirrorOf>
      <url>https://maven.aliyun.com/repository/public</url>
    </mirror>
  </mirrors>
</settings>
EOF
fi
(cd "$SRC/backend" && mvn -B -q -DskipTests package)
cp -f "$SRC/backend/target/appwatchdoctor.jar" "$DIR/app/appwatchdoctor.jar"

echo "== [3/6] build frontend (npm, npmmirror) =="
if [ -d "$SRC/frontend" ]; then
  (cd "$SRC/frontend" && npm install --registry=https://registry.npmmirror.com --no-audit --no-fund && npm run build)
  rm -rf "$DIR"/web/*
  cp -r "$SRC/frontend/dist/"* "$DIR/web/"
fi

echo "== [4/6] env file (first run generates admin password + jwt secret) =="
if [ ! -f "$DIR/app.env" ]; then
  ADMIN_PWD="Awd-$(openssl rand -hex 4)"
  JWT=$(openssl rand -base64 36 | tr -d '\n')
  cat > "$DIR/app.env" <<EOF
SERVER_PORT=18080
WATCHDOCTOR_DATA_DIR=$DIR/data
ADMIN_USERNAME=admin
ADMIN_PASSWORD=$ADMIN_PWD
JWT_SECRET=$JWT
SCHEDULER_ENABLED=true
TZ=Asia/Shanghai
EOF
  chmod 600 "$DIR/app.env"
  echo "generated new $DIR/app.env"
fi
grep -q '^BARK_BASE_URL=' "$DIR/app.env" || echo 'BARK_BASE_URL=' >> "$DIR/app.env"
grep -q '^LLM_API_KEY=' "$DIR/app.env" || echo 'LLM_API_KEY=' >> "$DIR/app.env"

echo "== [5/6] systemd + nginx =="
cp -f "$SRC/deploy/appwatchdoctor.service" /etc/systemd/system/appwatchdoctor.service
systemctl daemon-reload
systemctl enable appwatchdoctor >/dev/null 2>&1 || true
systemctl restart appwatchdoctor

cp -f "$SRC/deploy/nginx-appwatchdoctor.conf" /etc/nginx/sites-available/appwatchdoctor.conf
ln -sf /etc/nginx/sites-available/appwatchdoctor.conf /etc/nginx/sites-enabled/appwatchdoctor.conf
python3 - <<'PY'
import re
p = '/etc/nginx/sites-enabled/default'
s = open(p).read()
# remove any previous managed block, then re-insert the current one before the real server{} closing brace
s = re.sub(r'\n?[ \t]*# --- appWatchDoctor \(managed by deploy\) ---.*?# --- /appWatchDoctor ---\n?', '\n', s, flags=re.S)
snippet = open('/opt/appwatchdoctor/src/deploy/nginx-watchdoctor-location.conf').read().strip('\n')
lines = s.split('\n')
idx = None
for i, l in enumerate(lines):
    if l == '}' or (l.startswith('}') and l.strip() == '}'):
        idx = i
        break
if idx is not None:
    lines[idx:idx] = ['', snippet, '']
    s = '\n'.join(lines)
open(p, 'w').write(s)
print('port-80 site: /watchdoctor/ location refreshed')
PY
nginx -t
systemctl reload nginx
command -v ufw >/dev/null 2>&1 && (ufw allow 18081/tcp >/dev/null 2>&1 || true)

echo "== [6/6] health check =="
ok=0
for i in $(seq 1 40); do
  if curl -sf http://127.0.0.1:18080/api/v1/ping >/dev/null 2>&1; then ok=1; break; fi
  sleep 1
done
if [ "$ok" = "1" ]; then
  echo "backend is UP:"
  curl -s http://127.0.0.1:18080/api/v1/ping; echo
  echo "frontend via 18081:"; curl -s -o /dev/null -w "  HTTP %{http_code}\n" http://127.0.0.1:18081/
  echo "frontend via 80/watchdoctor/:"; curl -s -o /dev/null -w "  HTTP %{http_code}\n" http://127.0.0.1/watchdoctor/
  echo "ADMIN_PASSWORD=$(grep '^ADMIN_PASSWORD=' "$DIR/app.env" | cut -d= -f2-)"
else
  echo "backend FAILED to start, last log lines:"; tail -40 "$DIR/logs/app.log"; exit 1
fi
