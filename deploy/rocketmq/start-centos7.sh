#!/usr/bin/env bash
# Development only: one NameServer + one Broker/Proxy on a CentOS Docker host.
# First deployment: bash start-centos7.sh <VM IPv4>
# Repair existing volume permissions: bash start-centos7.sh <VM IPv4> --repair-volumes
set -euo pipefail
umask 022

VM_IP="${1:?Usage: bash start-centos7.sh VM_IP [--repair-volumes]}"
MODE="${2:-deploy}"
IMAGE="apache/rocketmq:5.3.2"
NAMESRV="xyqg-core-rmq-namesrv"
BROKER="xyqg-core-rmq-broker"
NAMESRV_LOGS="xyqg-core-rmq-namesrv-logs"
BROKER_LOGS="xyqg-core-rmq-broker-logs"
BROKER_STORE="xyqg-core-rmq-store"
BASE_DIR="$(cd "$(dirname "$0")" && pwd)"
CONFIG_DIR="$BASE_DIR/runtime-config"
APP_DIR="/home/rocketmq/rocketmq-5.3.2"

fail() { printf '%s\n' "$*" >&2; exit 1; }

show_runtime_logs() {
    local name="$1"
    local log_volume="$NAMESRV_LOGS"
    [[ "$name" != "$BROKER" ]] || log_volume="$BROKER_LOGS"
    docker logs --tail 80 "$name" || true
    # The first initialization error may be in a file rather than Docker stdout.
    docker run --rm --pull=never --network none --entrypoint sh \
        --mount "type=volume,src=$log_volume,dst=/logs,readonly" \
        "$IMAGE" -c '
            for file in /logs/rocketmqlogs/namesrv.log /logs/rocketmqlogs/broker.log /logs/rocketmqlogs/proxy.log /logs/rocketmqlogs/storeerror.log; do
                if [ -f "$file" ]; then
                    printf "\n--- %s ---\n" "$file"
                    tail -n 60 "$file"
                fi
            done
        ' || true
}

wait_port() {
    local name="$1"
    local port="$2"
    local i
    for i in {1..60}; do
        if [[ "$(docker inspect -f '{{.State.Running}}' "$name")" != "true" ]]; then
            show_runtime_logs "$name"
            fail "$name exited. Inspect the logs above before continuing."
        fi
        if docker exec "$name" bash -c "exec 3<>/dev/tcp/127.0.0.1/$port" >/dev/null 2>&1; then
            return 0
        fi
        sleep 2
    done
    show_runtime_logs "$name"
    fail "$name did not become ready. Inspect the logs above before continuing."
}

prepare_volumes() {
    # Fresh named volumes can be owned by root; the image runs as rocketmq.
    # Change ownership only inside the three dedicated RocketMQ volumes.
    printf 'Preparing RocketMQ log/store volume permissions...\n'
    docker run --rm --pull=never --network none --user 0:0 --entrypoint sh \
        --mount "type=volume,src=$NAMESRV_LOGS,dst=/mnt/namesrv-logs" \
        --mount "type=volume,src=$BROKER_LOGS,dst=/mnt/broker-logs" \
        --mount "type=volume,src=$BROKER_STORE,dst=/mnt/store" \
        "$IMAGE" -ec '
            owner="$(id -u rocketmq):$(id -g rocketmq)"
            for directory in /mnt/namesrv-logs /mnt/broker-logs /mnt/store; do
                chown -R "$owner" "$directory"
                chmod u+rwx "$directory"
            done
        '
    # Verify actual writes as the image default user, not as root.
    docker run --rm --pull=never --network none --entrypoint sh \
        --mount "type=volume,src=$NAMESRV_LOGS,dst=/mnt/namesrv-logs" \
        --mount "type=volume,src=$BROKER_LOGS,dst=/mnt/broker-logs" \
        --mount "type=volume,src=$BROKER_STORE,dst=/mnt/store" \
        "$IMAGE" -ec '
            mkdir -p /mnt/namesrv-logs/rocketmqlogs /mnt/broker-logs/rocketmqlogs /mnt/store/config
            for directory in /mnt/namesrv-logs/rocketmqlogs /mnt/broker-logs/rocketmqlogs /mnt/store/config; do
                probe="$(mktemp "$directory/.xyqg-write-check.XXXXXX")"
                rm -- "$probe"
            done
            printf "Volume write checks passed.\n"
        '
}

# Limit the short-lived mqadmin JVM too; it runs alongside the Broker.
admin() {
    docker exec \
        -e "JAVA_OPT_EXT=-Xms64m -Xmx256m -Xmn64m -XX:MaxMetaspaceSize=128m" \
        "$BROKER" sh mqadmin "$@"
}

finish_deployment() {
    admin updateTopic -n 127.0.0.1:9876 -b "$VM_IP:10911" \
        -t xyqg-core-orders -r 4 -w 4 -a '+message.type=NORMAL'
    admin updateSubGroup -n 127.0.0.1:9876 -b "$VM_IP:10911" \
        -g xyqg-core-order-consumer
    admin updateTopic -n 127.0.0.1:9876 -b "$VM_IP:10911" \
        -t xyqg-core-reminders -r 4 -w 4 -a '+message.type=DELAY'
    admin updateSubGroup -n 127.0.0.1:9876 -b "$VM_IP:10911" \
        -g xyqg-core-reminder-consumer
    admin clusterList -n 127.0.0.1:9876
    admin updateTopic -n 127.0.0.1:9876 -b "$VM_IP:10911" \
        -t xyqg-core-orders-replay -r 4 -w 4 -a '+message.type=NORMAL'
    admin updateSubGroup -n 127.0.0.1:9876 -b "$VM_IP:10911" -g xyqg-core-replay-consumer
    admin updateSubGroup -n 127.0.0.1:9876 -b "$VM_IP:10911" -g xyqg-core-dlq-reader
    printf '\nDeployment commands completed. Verify Proxy connectivity from Windows:\n'
    printf 'Test-NetConnection %s -Port 8081\n' "$VM_IP"
    printf 'Application endpoint (seckill.core.endpoints): %s:8081\n' "$VM_IP"
    printf 'Logs: docker logs --tail 100 %s\n' "$BROKER"
    printf 'MySQL, Redis and the firewall were not modified.\n'
}

verify_repair_mount() {
    local name="$1" destination="$2" volume="$3" actual
    actual="$(docker inspect --format "{{range .Mounts}}{{if eq .Destination \"$destination\"}}{{.Type}}:{{.Name}}{{end}}{{end}}" "$name")"
    [[ "$actual" == "volume:$volume" ]] || fail "Unexpected mount for $name at $destination ($actual). No services stopped."
}

[[ "$#" -le 2 ]] || fail "Usage: bash $0 <VM IPv4> [--repair-volumes]"
case "$MODE" in
    deploy|--repair-volumes) ;;
    *) fail "Usage: bash $0 <VM IPv4> [--repair-volumes]" ;;
esac
[[ "$VM_IP" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail "Usage: bash $0 <VM IPv4> [--repair-volumes]"
# Read all address output: grep -q can cause ip to receive SIGPIPE under pipefail.
ip -4 addr show | grep -F " $VM_IP/" >/dev/null || fail "$VM_IP is not assigned to this VM."
docker info >/dev/null || fail "Docker daemon is not available."

if [[ "$MODE" == "--repair-volumes" ]]; then
    # Validate everything before stopping either existing test service.
    for name in "$NAMESRV" "$BROKER"; do
        docker container inspect "$name" >/dev/null 2>&1 || fail "Container $name does not exist; use first deployment for a new environment."
        [[ "$(docker inspect -f '{{.Config.Image}}' "$name")" == "$IMAGE" ]] || fail "Unexpected image for $name. No services stopped."
    done
    verify_repair_mount "$NAMESRV" /home/rocketmq/logs "$NAMESRV_LOGS"
    verify_repair_mount "$BROKER" /home/rocketmq/logs "$BROKER_LOGS"
    verify_repair_mount "$BROKER" /home/rocketmq/store "$BROKER_STORE"
    for volume in "$NAMESRV_LOGS" "$BROKER_LOGS" "$BROKER_STORE"; do
        docker volume inspect "$volume" >/dev/null || fail "Volume $volume is missing. No services stopped."
    done
    docker image inspect "$IMAGE" >/dev/null || fail "Local image $IMAGE is missing. No services stopped."
    printf 'Repair mode: stopping the two RocketMQ containers; existing data/configuration will be retained.\n'
    for name in "$BROKER" "$NAMESRV"; do
        if [[ "$(docker inspect -f '{{.State.Running}}' "$name")" == "true" ]]; then
            docker stop "$name"
        fi
    done
    prepare_volumes
    docker start "$NAMESRV"
    wait_port "$NAMESRV" 9876
    docker start "$BROKER"
    wait_port "$BROKER" 8081
    finish_deployment
    exit 0
fi

MEM_MB="$(awk '/MemTotal:/ {printf "%.0f", $2/1024}' /proc/meminfo)"
AVAILABLE_MB="$(awk '/MemAvailable:/ {printf "%.0f", $2/1024}' /proc/meminfo)"
[[ "$MEM_MB" -ge 3800 ]] || fail "RAM is only $MEM_MB MiB. Expand the VM to 6-8 GiB (at least 4 GiB) first."
[[ "$AVAILABLE_MB" -ge 2200 ]] || fail "Available RAM is only $AVAILABLE_MB MiB. Free memory or expand the VM first."
# Refuse to overwrite existing services or bind occupied ports.
for name in "$NAMESRV" "$BROKER"; do
    if docker container inspect "$name" >/dev/null 2>&1; then
        fail "Container $name already exists. Inspect it with docker logs/docker inspect; this script will not replace it. For the known volume permission issue, use --repair-volumes."
    fi
done
LISTENING="$(ss -lnt | awk 'NR>1 {sub(/.*:/,"",$4); print $4}')"
for port in 9876 10911 10909 10912 8080 8081 5557; do
    if grep -qx "$port" <<< "$LISTENING"; then
        fail "Port $port is occupied. Resolve the conflict before deployment."
    fi
done

mkdir -p "$CONFIG_DIR"
cat > "$CONFIG_DIR/broker.conf" <<EOF
brokerClusterName=DefaultCluster
brokerName=xyqg-core-broker
brokerId=0
brokerRole=ASYNC_MASTER
brokerIP1=$VM_IP
namesrvAddr=127.0.0.1:9876
listenPort=10911
flushDiskType=ASYNC_FLUSH
autoCreateTopicEnable=false
autoCreateSubscriptionGroup=false
mappedFileSizeCommitLog=67108864
mappedFileSizeConsumeQueue=300000
metricsExporterType=PROM
metricsPromExporterPort=5557
metricsPromExporterHost=$VM_IP
EOF

cat > "$CONFIG_DIR/rmq-proxy.json" <<EOF
{
  "rocketMQClusterName": "DefaultCluster",
  "localServeAddr": "$VM_IP",
  "grpcServerPort": 8081
}
EOF

docker pull "$IMAGE"
prepare_volumes
# Named volumes retain data; always restores containers when Docker starts at boot.
docker run -d --name "$NAMESRV" --network host --restart=always \
    --memory=512m --memory-swap=512m \
    -e "JAVA_OPT_EXT=-Xms128m -Xmx256m -Xmn64m -XX:MaxMetaspaceSize=128m" \
    -v "$NAMESRV_LOGS:/home/rocketmq/logs" \
    "$IMAGE" sh mqnamesrv
wait_port "$NAMESRV" 9876

docker run -d --name "$BROKER" --network host --restart=always \
    --memory=2g --memory-swap=2g \
    -e NAMESRV_ADDR=127.0.0.1:9876 \
    -e "JAVA_OPT_EXT=-Xms512m -Xmx1024m -XX:MaxDirectMemorySize=256m -XX:MaxMetaspaceSize=256m" \
    -v "$CONFIG_DIR/broker.conf:$APP_DIR/conf/broker.conf:ro,Z" \
    -v "$CONFIG_DIR/rmq-proxy.json:$APP_DIR/conf/rmq-proxy.json:ro,Z" \
    -v "$BROKER_STORE:/home/rocketmq/store" \
    -v "$BROKER_LOGS:/home/rocketmq/logs" \
    "$IMAGE" sh mqbroker --enable-proxy -c "$APP_DIR/conf/broker.conf"
wait_port "$BROKER" 8081
finish_deployment
