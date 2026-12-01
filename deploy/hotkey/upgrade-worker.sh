#!/usr/bin/env bash
# Upgrade only the existing project's Worker. Keep a rollback JAR and all middleware data.
set -euo pipefail
BASE_DIR="$(cd "$(dirname "$0")" && pwd)"
INSTALL_DIR="/opt/xyqg-hotkey"
SERVICE="xyqg-hotkey-worker.service"
fail(){ printf '%s\n' "$*" >&2; exit 1; }
[[ "$(id -u)" -eq 0 ]] || fail "Run as root."
[[ -f "$INSTALL_DIR/worker.jar" ]] || fail "Existing Worker not found; use start-centos7.sh for first installation."
systemctl cat "$SERVICE" >/dev/null 2>&1 || fail "Existing Worker service not found."
systemctl show "$SERVICE" -p ExecStart | grep -F "$INSTALL_DIR/worker.jar" >/dev/null || fail "Worker service uses an unexpected JAR path."
(cd "$BASE_DIR" && sha256sum -c xyqg-hotkey-worker.jar.sha256)
BACKUP="$INSTALL_DIR/worker.jar.backup-$(date +%Y%m%d-%H%M%S)-$$"
cp -p "$INSTALL_DIR/worker.jar" "$BACKUP"
install -m 0644 "$BASE_DIR/xyqg-hotkey-worker.jar" "$INSTALL_DIR/worker.jar.new"
rollback(){
    printf 'Worker upgrade failed; restoring %s\n' "$BACKUP" >&2
    systemctl stop "$SERVICE" || true
    cp -p "$BACKUP" "$INSTALL_DIR/worker.jar.rollback"
    mv -f "$INSTALL_DIR/worker.jar.rollback" "$INSTALL_DIR/worker.jar"
    systemctl start "$SERVICE" || true
}
if ! systemctl stop "$SERVICE"; then fail "Could not stop the Worker; original JAR retained."; fi
mv -f "$INSTALL_DIR/worker.jar.new" "$INSTALL_DIR/worker.jar"
if ! systemctl start "$SERVICE"; then rollback; exit 1; fi
ready=false
for i in {1..60}; do
    if systemctl is-active --quiet "$SERVICE" && \
       curl -fsS --max-time 2 http://127.0.0.1:9902/actuator/health >/dev/null 2>&1 && \
       (exec 3<>/dev/tcp/127.0.0.1/11111) >/dev/null 2>&1 && \
       docker exec xyqg-hotkey-etcd etcdctl --endpoints=http://127.0.0.1:2379 get /jd/workers/xyqg-core/ --prefix --print-value-only | grep -F ':11111' >/dev/null; then ready=true; break; fi
    sleep 1
done
if [[ "$ready" != true ]]; then journalctl -u "$SERVICE" -n 80 --no-pager; rollback; exit 1; fi
printf '\nHotKey Worker upgraded. Rollback copy: %s\n' "$BACKUP"
systemctl is-active "$SERVICE"
systemctl is-enabled "$SERVICE"
sha256sum "$INSTALL_DIR/worker.jar"
printf 'Existing etcd rules, MySQL, Redis and RocketMQ were preserved.\n'
