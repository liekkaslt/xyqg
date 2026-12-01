#!/usr/bin/env bash
# Run once on the existing CentOS development VM. Keeps MySQL, Redis and RocketMQ intact.
set -euo pipefail
VM_IP="${1:?Usage: bash start-centos7.sh VM_IP}"
ETCD_IMAGE="quay.io/coreos/etcd:v3.5.18"
ETCD_CONTAINER="xyqg-hotkey-etcd"
ETCD_VOLUME="xyqg-hotkey-etcd-data"
SERVICE="xyqg-hotkey-worker.service"
BASE_DIR="$(cd "$(dirname "$0")" && pwd)"
INSTALL_DIR="/opt/xyqg-hotkey"
fail(){ printf '%s\n' "$*" >&2; exit 1; }
[[ "$(id -u)" -eq 0 ]] || fail "Run as root."
[[ "$VM_IP" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail "Usage: bash $0 <VM IPv4>"
ip -4 addr show | grep -F " $VM_IP/" >/dev/null || fail "$VM_IP is not assigned to this VM."
[[ -f "$BASE_DIR/xyqg-hotkey-worker.jar" && -f "$BASE_DIR/xyqg-hotkey-worker.jar.sha256" ]] || fail "Upload the complete hotkey-deploy bundle first."
(cd "$BASE_DIR" && sha256sum -c xyqg-hotkey-worker.jar.sha256)
JAVA_BIN="$(readlink -f "$(command -v java)")"
[[ "$JAVA_BIN" == /* && "$JAVA_BIN" != *' '* ]] || fail "Java executable path is unsupported."
"$JAVA_BIN" -version
systemctl is-active --quiet docker || fail "Start Docker before the first installation."
AVAILABLE_MB="$(awk '/MemAvailable:/ {printf "%.0f", $2/1024}' /proc/meminfo)"
if ! docker container inspect "$ETCD_CONTAINER" >/dev/null 2>&1; then
    [[ "$AVAILABLE_MB" -ge 700 ]] || fail "Only $AVAILABLE_MB MiB available; free at least 700 MiB before adding HotKey."
    for port in 2379 2380; do
        if ss -lnt | awk 'NR>1 {sub(/.*:/,"",$4); print $4}' | grep -x "$port" >/dev/null; then fail "Port $port is already occupied; no existing service was changed."; fi
    done
fi
if ! systemctl is-active --quiet "$SERVICE"; then
    for port in 11111 9902; do
        if ss -lnt | awk 'NR>1 {sub(/.*:/,"",$4); print $4}' | grep -x "$port" >/dev/null; then fail "Port $port is already occupied; inspect it first."; fi
    done
fi
docker image inspect "$ETCD_IMAGE" >/dev/null 2>&1 || docker pull "$ETCD_IMAGE"
if docker container inspect "$ETCD_CONTAINER" >/dev/null 2>&1; then
    [[ "$(docker inspect -f '{{.Config.Image}}' "$ETCD_CONTAINER")" == "$ETCD_IMAGE" ]] || fail "Existing etcd container uses an unexpected image."
    docker update --restart=always "$ETCD_CONTAINER" >/dev/null
    if [[ "$(docker inspect -f '{{.State.Running}}' "$ETCD_CONTAINER")" != true ]]; then docker start "$ETCD_CONTAINER"; fi
else
    docker run -d --name "$ETCD_CONTAINER" --network host --restart=always --memory=256m --memory-swap=256m \
        -e GOMEMLIMIT=128MiB -v "$ETCD_VOLUME:/etcd-data" "$ETCD_IMAGE" /usr/local/bin/etcd \
        --name xyqg-hotkey --data-dir /etcd-data --listen-client-urls http://127.0.0.1:2379 \
        --advertise-client-urls http://127.0.0.1:2379 --listen-peer-urls http://127.0.0.1:2380 \
        --initial-advertise-peer-urls http://127.0.0.1:2380 --initial-cluster xyqg-hotkey=http://127.0.0.1:2380 \
        --auto-compaction-retention=1 --quota-backend-bytes=134217728
fi
ready=false
for i in {1..30}; do
    if docker exec "$ETCD_CONTAINER" etcdctl --endpoints=http://127.0.0.1:2379 endpoint health >/dev/null 2>&1; then ready=true; break; fi
    sleep 1
done
[[ "$ready" == true ]] || fail "etcd did not become ready; inspect docker logs $ETCD_CONTAINER."
docker exec "$ETCD_CONTAINER" etcdctl --endpoints=http://127.0.0.1:2379 put /jd/rules/xyqg-core \
    '[{"key":"activity:","prefix":true,"interval":2,"threshold":20,"duration":60}]'
install -d -m 0755 "$INSTALL_DIR"
install -m 0644 "$BASE_DIR/xyqg-hotkey-worker.jar" "$INSTALL_DIR/worker.jar.new"
mv -f "$INSTALL_DIR/worker.jar.new" "$INSTALL_DIR/worker.jar"
cat > /etc/systemd/system/xyqg-hotkey-worker.service <<EOF
[Unit]
Description=HM DP JD HotKey development Worker
After=network-online.target docker.service
Requires=docker.service
Wants=network-online.target
[Service]
Type=simple
WorkingDirectory=$INSTALL_DIR
ExecStart=$JAVA_BIN -Xms64m -Xmx256m -XX:MaxDirectMemorySize=64m -XX:MaxMetaspaceSize=128m -Dio.netty.allocator.numDirectArenas=2 -Dio.netty.allocator.maxOrder=7 -jar $INSTALL_DIR/worker.jar --etcd.server=http://127.0.0.1:2379 --etcd.workerPath=xyqg-core --local.address=$VM_IP --netty.port=11111 --server.port=9902 --thread.count=2 --disruptor.bufferSize=1024 --logging.level.com.jd.platform.hotkey.worker.starters.EtcdStarter=ERROR --logging.level.com.jd.platform.hotkey.worker.netty.pusher=WARN
Restart=always
RestartSec=5
TimeoutStopSec=20
[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable docker.service "$SERVICE"
systemctl restart "$SERVICE"
if systemctl is-active --quiet firewalld; then
    firewall-cmd --permanent --add-port=11111/tcp
    firewall-cmd --add-port=11111/tcp
fi
ready=false
for i in {1..60}; do
    if curl -fsS --max-time 2 http://127.0.0.1:9902/actuator/health >/dev/null 2>&1 && \
       (exec 3<>/dev/tcp/127.0.0.1/11111) >/dev/null 2>&1 && \
       docker exec "$ETCD_CONTAINER" etcdctl --endpoints=http://127.0.0.1:2379 get /jd/workers/xyqg-core/ --prefix --print-value-only | grep -F "$VM_IP:11111" >/dev/null; then ready=true; break; fi
    sleep 1
done
if [[ "$ready" != true ]]; then journalctl -u "$SERVICE" -n 80 --no-pager; fail "Worker is not ready. Existing project middleware were not restarted."; fi
printf '\nHotKey Worker ready at %s:11111\n' "$VM_IP"
systemctl is-enabled "$SERVICE"
systemctl is-active "$SERVICE"
docker inspect --format '{{.Name}} restart={{.HostConfig.RestartPolicy.Name}} status={{.State.Status}}' "$ETCD_CONTAINER"
printf 'Future VM boots start Docker/etcd and the Worker automatically.\n'
