# Linux / CentOS 7 开发环境检查

首次部署的完整顺序、SQL、配置模板与克隆后启动说明见[首次部署与启动](getting-started.md)。本文聚焦已有环境的自启、端口和故障排查，不依赖开发机的固定盘符或目录。

脚本面向已有 CentOS 7 Docker 环境的单机开发验证。主后端使用 JDK 17；HotKey Worker 构建为 Java 8 字节码。MySQL 8、Redis 7、RocketMQ 5.3.2 和 HotKey/etcd 均有实际用途。

## 自启状态

按实际服务名检查：

```bash
systemctl is-enabled docker mysqld redis
systemctl is-active docker mysqld redis
docker inspect --format '{{.Name}} restart={{.HostConfig.RestartPolicy.Name}} status={{.State.Status}}' xyqg-core-rmq-namesrv xyqg-core-rmq-broker xyqg-hotkey-etcd
systemctl is-enabled xyqg-hotkey-worker
systemctl is-active xyqg-hotkey-worker
```

首次安装脚本使用 restart=always 并启用 Worker systemd 服务。已有 RocketMQ 容器可设置一次：

```bash
docker update --restart=always xyqg-core-rmq-namesrv xyqg-core-rmq-broker
```

不要重复执行首次创建脚本；保留数据库、命名卷和已有配置。

## 端口与日志

```bash
hostname -I
ip -4 -o addr show
ss -lntp | grep -E ':(3306|6379|9876|10911|8081|5557|11111)\b'
docker ps -a --filter name=xyqg-core-rmq
docker logs --tail 100 xyqg-core-rmq-namesrv
docker logs --tail 100 xyqg-core-rmq-broker
journalctl -u xyqg-hotkey-worker -n 80 --no-pager
curl --noproxy '*' -fsS http://127.0.0.1:9902/actuator/health
```

容器使用 host 网络时，docker ps 的 PORTS 为空不代表未监听。Broker 指标绑定部署时传入的主机 IP，可访问 http://实际IP:5557/metrics。

Windows PowerShell：

```powershell
$VmIp = '192.0.2.10' # 替换为实际地址
Test-NetConnection $VmIp -Port 3306
Test-NetConnection $VmIp -Port 6379
Test-NetConnection $VmIp -Port 8081
Test-NetConnection $VmIp -Port 11111
```

应用连接 Proxy 的 8081，死信读取使用 NameServer 的 9876。TCP 连通后仍需验证实际接口与消息收发。

## Docker 下载失败

宿主机浏览器能使用代理，不表示 Docker daemon 自动使用相同代理。检查 docker info 中的 HTTP/HTTPS Proxy，以及代理监听和转发是否存活；不要把个人代理地址提交到项目配置。

首次镜像下载成功后，已有容器和 Worker 的正常自启不依赖下载代理。不要通过删除数据卷或重导 SQL 解决网络问题。

## RocketMQ 卷权限

镜像默认 rocketmq 用户 UID/GID 为 3000:3000。旧安装若出现日志或存储目录不可写，上传最新 start-centos7.sh 后使用恢复模式：

```bash
bash /root/xyqg-core-rocketmq/start-centos7.sh 实际IP --repair-volumes
```

该模式核对容器镜像和专用卷后修复归属并恢复服务，保留原卷数据，不操作 MySQL、Redis 或防火墙。细节见[RocketMQ 部署](../deploy/rocketmq/README.md)。

## 已有数据

保留原 application.yml；不要重跑 sql/core/01_schema_and_demo.sql。启动迁移会按幂等检查点核对月表和增量结构。需要核验时使用 sql/verify 中的只读 SQL。

HotKey 升级使用带备份与失败回滚的 upgrade-worker.sh，见[Worker 部署](../deploy/hotkey/README.md)。
