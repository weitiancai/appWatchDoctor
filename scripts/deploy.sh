#!/usr/bin/env bash
# One-shot deploy from the local machine:
#   ./scripts/deploy.sh
# Uploads backend + frontend + deploy files to the Linux server, then runs remote-install.sh there.
# Override target with HOST=root@1.2.3.4 ./scripts/deploy.sh
set -euo pipefail

HOST=${HOST:-root@139.9.131.21}
DIR=/opt/appwatchdoctor
SSH="ssh -o BatchMode=yes -o ConnectTimeout=15 $HOST"

echo "== uploading sources to $HOST:$DIR/src =="
$SSH "mkdir -p $DIR/src/frontend $DIR/src/backend $DIR/src/deploy"
tar czf - --exclude node_modules --exclude dist --exclude target backend/pom.xml backend/src frontend/package.json frontend/vite.config.ts frontend/tsconfig.json frontend/index.html frontend/src deploy scripts 2>/dev/null \
  | $SSH "tar xzf - -C $DIR/src 2>/dev/null"

echo "== running remote installer =="
$SSH "bash $DIR/src/scripts/remote-install.sh"
