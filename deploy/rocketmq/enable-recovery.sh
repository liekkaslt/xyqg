#!/usr/bin/env bash
# Existing installation: create replay metadata and enable the Broker's built-in metrics exporter.
set -euo pipefail
VM_IP="${1:?Usage: bash enable-recovery.sh VM_IP}"
BROKER=xyqg-core-rmq-broker
DEST=/home/rocketmq/rocketmq-5.3.2/conf/broker.conf
fail() { printf '%s\n' "$*" >&2; exit 1; }
[[ "$#" -le 1 && "$VM_IP" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail 'Usage: bash enable-recovery.sh <VM IPv4>'
ip -4 addr show | grep -F " $VM_IP/" >/dev/null || fail 'The supplied IPv4 is not assigned to this VM.'
[[ "$(docker inspect --format '{{.State.Running}}' "$BROKER")" == true ]] || fail 'Start the existing Broker first.'
CONFIG="$(docker inspect --format '{{range .Mounts}}{{if eq .Destination "/home/rocketmq/rocketmq-5.3.2/conf/broker.conf"}}{{.Source}}{{end}}{{end}}' "$BROKER")"
[[ -f "$CONFIG" && "$CONFIG" == /*/runtime-config/broker.conf ]] || fail 'Unexpected Broker config mount; no services changed.'
admin() { docker exec -e 'JAVA_OPT_EXT=-Xms64m -Xmx256m -Xmn64m -XX:MaxMetaspaceSize=128m' "$BROKER" sh mqadmin "$@"; }
ready() { curl --noproxy '*' -fsS --connect-timeout 2 --max-time 3 "http://$VM_IP:5557/metrics" >/dev/null 2>&1; }
wait_ready() { for attempt in $(seq 1 45); do if ready; then return 0; fi; sleep 1; done; return 1; }
if ! ready; then
    if ss -lnt | awk 'NR>1 {print $4}' | grep -E ':5557$' >/dev/null; then fail 'Port 5557 is already occupied; no configuration changed.'; fi
    BACKUP="$CONFIG.backup-recovery-$(date +%Y%m%d-%H%M%S)-$$"
    cp -p -- "$CONFIG" "$BACKUP"
    TEMP="$(mktemp "$(dirname "$CONFIG")/.recovery.XXXXXX")"
    awk '!/^[[:space:]]*(metricsExporterType|metricsPromExporterPort|metricsPromExporterHost)[[:space:]]*=/' "$CONFIG" >"$TEMP"
    printf '\nmetricsExporterType=PROM\nmetricsPromExporterPort=5557\nmetricsPromExporterHost=%s\n' "$VM_IP" >>"$TEMP"
    # Keep the bind-mounted inode and its SELinux label intact.
    cat "$TEMP" >"$CONFIG"
    rm -- "$TEMP"
    if ! docker restart "$BROKER" >/dev/null || ! wait_ready; then
        cat "$BACKUP" >"$CONFIG"
        docker restart "$BROKER" >/dev/null || true
        fail "Metrics startup failed; original config restored. Inspect docker logs $BROKER. Backup: $BACKUP"
    fi
    printf 'Broker metrics enabled; original configuration backup: %s\n' "$BACKUP"
fi
admin updateTopic -n 127.0.0.1:9876 -b "$VM_IP:10911" -t xyqg-core-orders-replay -r 4 -w 4 -a '+message.type=NORMAL'
admin updateSubGroup -n 127.0.0.1:9876 -b "$VM_IP:10911" -g xyqg-core-replay-consumer
admin updateSubGroup -n 127.0.0.1:9876 -b "$VM_IP:10911" -g xyqg-core-dlq-reader
admin topicRoute -n 127.0.0.1:9876 -t xyqg-core-orders-replay
printf '\nRecovery topic/groups ready. Broker metrics: http://%s:5557/metrics\n' "$VM_IP"
printf 'Existing volumes, orders, stock and restart policies were preserved.\n'
