#!/usr/bin/env bash
# 把很大的 Apple 健康导出文件（如 导出.xml，1GB+）分块、带重试、带校验地传到服务器。
# 用法（本机运行，建议 nohup 后台跑）：
#   nohup ./scripts/upload-export.sh "/path/to/导出.xml" > /tmp/awd-upload.log 2>&1 &
# 完成后服务器上会有：/opt/appwatchdoctor/import/export.xml（已解压，校验通过）
#
# 可选环境变量：HOST=root@139.9.131.21  CHUNK=24m  WORK=/tmp/awd-upload
set -uo pipefail

SRC=${1:?usage: upload-export.sh <export.xml>}
HOST=${HOST:-root@139.9.131.21}
DIR=/opt/appwatchdoctor/import
CHUNK=${CHUNK:-24m}
WORK=${WORK:-/tmp/awd-upload}
SSH="ssh -o BatchMode=yes -o ConnectTimeout=20 -o ServerAliveInterval=20 -o ServerAliveCountMax=6"
SCP="scp -q -o BatchMode=yes -o ConnectTimeout=20 -o ServerAliveInterval=20 -o ServerAliveCountMax=6"

ts() { date '+%H:%M:%S'; }
log() { echo "[$(ts)] $*"; }

mkdir -p "$WORK/parts"
GZ="$WORK/export.xml.gz"

# ---------- 1) compress (skip if already done) ----------
if [ ! -f "$GZ.done" ]; then
  log "[1/5] compressing $(du -h "$SRC" | cut -f1) -> gzip ..."
  rm -f "$GZ" "$GZ.done"
  if ! gzip -5 -c "$SRC" > "$GZ"; then log "ERROR compress failed"; exit 1; fi
  touch "$GZ.done"
  log "      compressed to $(du -h "$GZ" | cut -f1)"
else
  log "[1/5] gzip already exists ($(du -h "$GZ" | cut -f1))"
fi

# ---------- 2) split (skip if already done) ----------
if [ ! -f "$WORK/split.done" ]; then
  log "[2/5] splitting into ${CHUNK} chunks ..."
  rm -f "$WORK"/parts/part-* "$WORK/split.done"
  split -b "$CHUNK" "$GZ" "$WORK/parts/part-"
  touch "$WORK/split.done"
  log "      $(ls "$WORK/parts" | wc -l | tr -d ' ') parts"
else
  log "[2/5] parts already prepared ($(ls "$WORK/parts" | wc -l | tr -d ' ') parts)"
fi

# ---------- 3) upload each part with retry; sha256 recorded on the server ----------
$SSH "$HOST" "mkdir -p $DIR/parts $DIR/sha"
log "[3/5] uploading parts -> $HOST:$DIR/parts"
for f in "$WORK"/parts/part-*; do
  name=$(basename "$f")
  size=$(wc -c < "$f" | tr -d ' ')
  want=$(shasum -a 256 "$f" | awk '{print $1}')
  have=$($SSH "$HOST" "cat $DIR/sha/$name.sha 2>/dev/null || true")
  if [ "$have" = "$want" ]; then
    log "      skip $name (already ok, sha matches)"
    continue
  fi
  ok=0
  for try in 1 2 3 4 5 6 7 8; do
    log "      upload $name ($((size/1024/1024)) MB) try $try ..."
    if $SCP "$f" "$HOST:$DIR/parts/$name.tmp"; then
      $SSH "$HOST" "mv $DIR/parts/$name.tmp $DIR/parts/$name && echo $want > $DIR/sha/$name.sha"
      ok=1
      break
    fi
    log "      attempt $try failed, retrying in 8s"
    sleep 8
  done
  if [ "$ok" != "1" ]; then log "ERROR $name failed after retries"; exit 1; fi
done
log "      all parts uploaded"

# ---------- 4) server-side: assemble + size/sha check ----------
log "[4/5] assembling on server ..."
gsize=$(wc -c < "$GZ" | tr -d ' ')
gsha=$(shasum -a 256 "$GZ" | awk '{print $1}')
rsha=$($SSH "$HOST" "cd $DIR && rm -f export.xml.gz export.xml && cat parts/part-* > export.xml.gz && echo \$(wc -c < export.xml.gz | tr -d ' ') \$(sha256sum export.xml.gz | awk '{print \$1}')")
rsize=$(echo "$rsha" | awk '{print $1}')
rsha2=$(echo "$rsha" | awk '{print $2}')
log "      local  size=$gsize sha=$gsha"
log "      remote size=$rsize sha=$rsha2"
if [ "$gsize" != "$rsize" ] || [ "$gsha" != "$rsha2" ]; then
  log "ERROR checksum/size mismatch — re-run this script (already-ok parts are skipped, bad parts will be re-sent)"
  exit 1
fi

# ---------- 5) gunzip on server ----------
log "[5/5] gunzip on server ..."
$SSH "$HOST" "cd $DIR && gunzip -kf export.xml.gz && ls -lh export.xml && wc -c export.xml"
log "DONE: /opt/appwatchdoctor/import/export.xml is ready for import"
