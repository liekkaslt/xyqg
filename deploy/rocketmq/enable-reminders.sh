#!/usr/bin/env bash
set -euo pipefail
VM_IP="${1:?Usage: bash enable-reminders.sh VM_IP}"
BROKER=xyqg-core-rmq-broker
[[ "$VM_IP" =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]] || { echo 'Invalid VM IPv4 address.' >&2; exit 1; }
addresses="$(ip -4 -o addr show | awk '{split($4,a,"/");print a[1]}')"
grep -Fx "$VM_IP" <<< "$addresses" >/dev/null || { echo 'IP is not assigned to this VM.' >&2; exit 1; }
[[ "$(docker inspect --format '{{.State.Status}}' "$BROKER")" == running ]] || { echo 'Start the existing RocketMQ Broker first.' >&2; exit 1; }
admin() { docker exec -e 'JAVA_OPT_EXT=-Xms64m -Xmx256m -Xmn64m -XX:MaxMetaspaceSize=128m' "$BROKER" sh mqadmin "$@"; }
admin updateTopic -n 127.0.0.1:9876 -b "$VM_IP:10911" -t xyqg-core-reminders -r 4 -w 4 -a '+message.type=DELAY'
admin updateSubGroup -n 127.0.0.1:9876 -b "$VM_IP:10911" -g xyqg-core-reminder-consumer
admin topicRoute -n 127.0.0.1:9876 -t xyqg-core-reminders
echo 'Reminder DELAY topic and consumer group are ready. Existing services, orders and inventory were preserved.'
