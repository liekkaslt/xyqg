# 首次部署与启动

以下路径均相对于根 pom.xml 所在目录；克隆位置可以自行选择。示例 IP 192.0.2.10 仅为占位，替换为 Linux 主机真实地址。

## 选择首次安装或已有环境

| 情况 | 操作 |
|---|---|
| 新的空环境 | 准备中间件，导入首次安装 SQL，创建本地配置后启动 |
| 已有订单与数据 | 保留原库、卷、配置；无需重导首次安装 SQL，启动迁移会幂等核对增量结构 |

应用连接的 MySQL 库和 orders.monthly.schema 必须一致。默认库名为 xyqg_core。

## 准备运行环境

- 开发机：JDK 17、Maven 3.8+、Node.js 22、pnpm 10.8.1。用 java -version、mvn -v、node -v、pnpm -v 确认，Maven 也必须使用 JDK 17。
- Linux：准备 MySQL 8、Redis 7 和 Docker；确保开发机可以访问所配置的服务地址与端口。
- HotKey Worker 需要宿主机 Java 8+；构建脚本需要 Python 3.10+，主业务应用使用 JDK 17。
- CentOS 7 脚本提供单机开发部署，不代表生产集群、高可用或公网部署方案。按已有服务和剩余内存调整虚拟机资源。

MySQL、Redis 已安装的环境复用原服务，不重复安装。对外访问按实际网络配置监听、认证和防火墙规则。

## RocketMQ

先在 Linux 建立脚本目录：

```bash
mkdir -p /root/xyqg-core-rocketmq
```

在 Windows PowerShell 的项目根目录上传：

```powershell
$VmIp = '192.0.2.10' # 替换为实际 IP
$VmTarget = "root@$VmIp"
scp .\deploy\rocketmq\start-centos7.sh .\deploy\rocketmq\enable-reminders.sh .\deploy\rocketmq\enable-recovery.sh .\sql\core\01_schema_and_demo.sql "${VmTarget}:/root/xyqg-core-rocketmq/"
```

在 Linux 执行，IP 也替换为实际值：

```bash
cd /root/xyqg-core-rocketmq
bash start-centos7.sh 192.0.2.10
bash enable-recovery.sh 192.0.2.10
```

首次脚本创建 NameServer、Broker/Proxy、下单 Topic 与提醒 DELAY Topic，并开启 Broker 指标。enable-recovery.sh 创建独立重放 Topic 和相关消费组。镜像固定为 apache/rocketmq:5.3.2。

已有容器跳过首次创建。若旧环境缺少提醒 Topic，执行 enable-reminders.sh；缺少重放资源则执行 enable-recovery.sh。不要通过删除卷或重建数据库来升级。

主要端口：NameServer 9876、Broker 10911、Proxy gRPC 8081、Broker 指标 5557。应用发送/消费连接 8081，死信读取客户端使用 9876。

## 初始化空数据库

仅首次安装在空的演示库执行下面命令。已有环境不要重跑。

```bash
mysql --default-character-set=utf8mb4 -u root -p < /root/xyqg-core-rocketmq/01_schema_and_demo.sql
```

输入数据库密码。SQL 创建 xyqg_core、基础表和演示数据，包含店铺 1、券 900001、初始库存 100。活动有效期按导入时刻计算。首次应用启动会补齐后续增量表、月表与检查点，无需逐个手动执行增量 SQL。

可在 mysql 终端检查：

```sql
USE xyqg_core;
SELECT voucher_id, stock, begin_time, end_time
FROM tb_seckill_voucher WHERE voucher_id = 900001;
SELECT COUNT(*) FROM tb_order_process;
```

自定义数据库名时，先修改首次安装 SQL 顶部的 CREATE DATABASE 与 USE，再保持本地 JDBC URL 和 orders.monthly.schema 一致。

## HotKey Worker

部署包属于生成物，不随源码提交，需要先构建。Windows 项目根目录执行：

```powershell
python deploy/hotkey/build-worker.py --maven mvn.cmd
scp -r .\.work\hotkey-deploy "${VmTarget}:/root/"
```

若 Maven 未加入 PATH，--maven 传入本机 mvn.cmd 的完整路径。Linux/macOS 构建可使用 --maven mvn。

在 Linux 首次安装：

```bash
bash /root/hotkey-deploy/start-centos7.sh 192.0.2.10
```

脚本核验源码构建产物的 SHA256，安装单节点 etcd 与 Worker 自启服务，规则为应用 xyqg-core、前缀 activity:、2 秒窗口达到 20 次识别热点、保留 60 秒。Worker TCP 为 11111，HTTP 健康端口为 9902；etcd 2379 仅在 Linux 本机使用。

已有 Worker 的升级与回滚见 [HotKey 部署](../deploy/hotkey/README.md)。

## 本地配置

复制模板，已有配置保留原文件：

```powershell
Copy-Item xyqg-core-service/src/main/resources/application.example.yml xyqg-core-service/src/main/resources/application.yml
```

编辑本地文件中的 xyqg.middleware-host 与 spring.datasource.password，或者通过环境变量覆盖模板。默认值如下：

| 环境变量 | 默认值 | 含义 |
|---|---|---|
| XYQG_MIDDLEWARE_HOST | 127.0.0.1 | MySQL、Redis、RocketMQ 和 HotKey 的共享示例地址 |
| XYQG_MYSQL_PORT | 3306 | MySQL 端口 |
| XYQG_MYSQL_DATABASE | xyqg_core | JDBC 与订单物理库的共同库名 |
| XYQG_MYSQL_USERNAME | root | 开发数据库用户名 |
| XYQG_MYSQL_PASSWORD | CHANGE_ME | 必须替换为自己的数据库密码 |
| XYQG_REDIS_PORT | 6379 | Redis 端口 |
| XYQG_REDIS_DATABASE | 0 | Redis DB |
| XYQG_REDIS_PASSWORD | 空 | 按实际 Redis 认证填写 |
| XYQG_ROCKETMQ_NAMESERVER_PORT | 9876 | NameServer 端口 |
| XYQG_ROCKETMQ_PROXY_PORT | 8081 | Proxy gRPC 端口 |
| XYQG_HOTKEY_PORT | 11111 | HotKey TCP 端口 |

组件分布于不同主机时，直接在本地 application.yml 分别设置 datasource.url、redis.host、seckill.core.endpoints、seckill.recovery.nameserver 与 activity.cache.hotkey.workers；公共行为配置不会覆盖这些个人地址。

application.yml 已被 Git 忽略。不要将个人密码、维护账号或监控密钥写入 application-core.yml。

## 构建与启动

根目录执行：

```bash
mvn -B clean package
java -jar xyqg-core-service/target/xyqg-core-service-0.0.1-SNAPSHOT.jar
```

IDEA 使用 JDK 17、重新加载根 Maven 工程，运行 org.javaup.XyqgApplication。每个同时运行的实例必须使用不同的 data-center-id / worker-id，见[节点租约](snowflake-node-lease.md)。

首次空库启动包含增量表、月表和分片元数据准备，可能比后续启动更久；等待 Started XyqgApplication 后再访问。明确的查询繁忙可稍后重试，不重导 SQL 或清空 Redis。

另开终端：

```bash
cd xyqg-vue3
pnpm install --frozen-lockfile
pnpm dev
```

访问 http://localhost:5173；活动页为 http://localhost:5173/voucherDetail/900001。可先 GET http://localhost:8085/voucher/900001/detail 核对活动元数据，该查询不会领取优惠券。

当前登录是开发演示：验证码接口返回演示验证码并记录日志，未接入短信供应商。普通浏览、登录和抢券不需要维护权限。

## 维护账号与监控

以自己的账号登录，查看 /user/me 返回的用户 ID，将该 ID 填到本地 application.yml：

```yaml
activity:
  cache:
    manager-user-ids: [你的用户ID]
```

将示例中的文字替换为实际数字。若文件已有 activity 节点，在原节点中修改，避免重复顶层 YAML 键。重启后可使用活动维护、对账与链路运维页面。默认空名单不会自动授予权限。

Windows 可选启动 Prometheus：

```powershell
powershell -ExecutionPolicy Bypass -File .\deploy\monitoring\start-windows.ps1 -BrokerIp $VmIp -Download
```

脚本首次下载官方二进制并核验 SHA256，生成 .work/monitoring 下的本地采集凭据。已下载时省略 -Download。首次远端部署显式传 -BrokerIp，地址记入忽略的 broker-ip.txt，后续可省略该参数。地址优先级为显式参数、XYQG_MIDDLEWARE_HOST、已记住的本地地址、127.0.0.1。

从项目根目录运行后端，可自动读取生成的指标凭据；IDEA 自定义工作目录时按[监控说明](recovery-monitoring.md)配置导入或设置 XYQG_METRICS_TOKEN。Prometheus 页面为 http://127.0.0.1:9090/targets，确认应用和 Broker 两个目标为 UP。

## 以后启动与升级

Linux 服务和容器首次配置自启后，每次启动虚拟机等待服务就绪即可。开发机再启动后端、前端及需要的监控；无需重跑安装脚本和 SQL。

升级时保留本地 application.yml、数据库和消息卷，重新构建并启动应用。HotKey 只有覆盖源码或依赖变更时才需要单独重建升级。Linux 服务检查与排障见 [CentOS 指南](centos7-deployment.md)。
