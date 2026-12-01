# RocketMQ 单机开发部署

镜像固定 apache/rocketmq:5.3.2，部署 NameServer 和 Broker/Proxy 两个容器。首次部署前准备 Docker、足够可用内存及服务网络；MySQL、Redis 继续使用已有实例。

完整上传、初始化、配置与启动顺序见[首次部署](../../docs/getting-started.md#rocketmq)。所有安装脚本显式接收 Linux 主机的实际 IPv4，不使用某台开发虚拟机的默认地址。

```bash
bash start-centos7.sh 实际IP
bash enable-recovery.sh 实际IP
```

首次脚本创建 xyqg-core-orders 普通 Topic、xyqg-core-order-consumer 消费组，以及 xyqg-core-reminders DELAY Topic 和提醒消费组。恢复脚本创建 xyqg-core-orders-replay、重放消费组及死信读取组。

已有安装只补齐所需元数据，不重复创建容器：

```bash
bash enable-reminders.sh 实际IP
bash enable-recovery.sh 实际IP
```

服务使用 Linux host 网络：9876 为 NameServer，10911 为 Broker，8081 为 Proxy gRPC，5557 为 Broker 内置 Prometheus Exporter。metricsExporterType=PROM，由 Prometheus 抓取 /metrics，未单独运行 Exporter JVM。

## 日志与卷

容器名为 xyqg-core-rmq-namesrv、xyqg-core-rmq-broker，日志和数据位于各自 Docker 命名卷。脚本初始化镜像用户的卷权限，不自动删除已有容器、卷或修改防火墙。

```bash
docker ps -a --filter name=xyqg-core-rmq
docker logs --tail 100 xyqg-core-rmq-broker
docker stats --no-stream
```

旧卷权限问题可用 bash start-centos7.sh 实际IP --repair-volumes，执行前先查看状态与日志；该模式核对专用卷并保留数据。

## 开机自动启动：已有环境仅配置一次

```bash
docker update --restart=always xyqg-core-rmq-namesrv xyqg-core-rmq-broker
docker inspect --format '{{.Name}} restart={{.HostConfig.RestartPolicy.Name}} status={{.State.Status}}' xyqg-core-rmq-namesrv xyqg-core-rmq-broker
```

Docker 服务也需启用自启。已有容器停止后可先启动 NameServer，再启动 Broker；保持数据卷。

## 来源

[RocketMQ 官方 Docker 说明](https://rocketmq.apache.org/docs/quickStart/02quickstartWithDocker/)与[原生指标说明](https://rocketmq.apache.org/docs/observability/01metrics/)。这是开发测试部署，不包含生产集群高可用和公网身份认证配置。
