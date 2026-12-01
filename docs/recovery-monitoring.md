# 异步链路观测、失败归档与受控恢复

## 当前行为

正常下单继续使用原 Topic 和八个消费线程，处理流水行锁、MySQL 条件扣库存、订单/用户索引/处理状态同库提交，以及提交后 Redis 确认/释放均保留。重放 Topic 使用独立消费组和一个消费线程，也调用同一个 `CoreOrderTransactionService`，没有第二套库存逻辑。

新增管理入口是前端 `/operations`，对账页中的“链路运维”链接仅对维护账号显示。后端所有记录、预检、创建与暂停接口都校验登录身份和 `activity.cache.manager-user-ids`。本地配置按用户授权加入最后一次抢券账号；其他环境应配置自己的维护名单。前端隐藏入口不能代替后端鉴权。

## 失败记录与死信归档

- 普通或重放消费发生异常时，消费返回失败，并尽力写入失败记录。数据库不可用时不确认消息，仍由 Broker 重试；恢复后可从死信补充归档。
- 使用与现有 Broker 一致的 RocketMQ 5.3.2 Remoting 拉取客户端读取普通订单与重放消费组的死信页。它不调用 ACK、重置原业务消费位点或删除 Broker 消息。读取位点保存在 `tb_core_reconcile_cursor` 的独立 `DLQ:` 检查点中。
- 每轮最多扫描八个队列，每页默认十条。扫描器取得数据库租约，在事务外拉消息；本页失败记录与检查点推进在同一个 MySQL 事务提交。归档失败或租约失效会回滚整页，原位点保留。保留期造成的偏移缺口记录日志和指标，不宣称可恢复 Broker 已经删除的历史。
- 合法消息按原消费组、订单号、预扣流水号去重。消息内容采用规范 JSON 和 SHA-256；同一流水出现不同内容时保留第一份并标记冲突。损坏、过大或归属冲突的消息只供核对，不能重放。
- 管理接口不接受原始消息体、用户身份或库存参数，只接受已有失败记录 ID。列表不输出原始消息体。

## 受控恢复

```mermaid
flowchart LR
  A[消费失败或死信归档] --> B[管理员预检]
  B --> C[创建幂等持久任务]
  C --> D[实例领取任务租约]
  D --> E[重新核对 MySQL 与 Redis]
  E --> F[共享发送预算与订单冷却]
  F --> G[独立重放 Topic]
  G --> H[原订单消费事务]
  H --> I[核对 MySQL 终态]
```

预检和每次执行都会使用原订单号精准路由，并检查：

1. 消息、失败记录和 MySQL 处理流水的订单、用户、活动、traceId、预扣时间完全对应。
2. `CREATED` 必须有匹配的正式订单，作为已成单结案；`CANCELED` 必须没有正式订单，跳过投递并保留原释放流程。
3. `PENDING` 或尚无处理流水时，必须没有正式订单；原预扣未超时，Redis 流水仍为 RESERVED，用户占用标记仍指向该流水。
4. 中间件暂不可用则等待重试；缺失、损坏或归属冲突则转人工核对。

预检不是成单承诺。即使预检后立即发生取消，消费端仍通过原处理流水锁和终态校验决定结果，不会把已取消订单改回待处理。原预扣期限不延长，原订单号和 traceId 不改变；Broker 会为新的投递产生新 messageId，并通过日志和任务记录关联。

同一失败记录只能有一条重放任务。重复点击返回已有任务，不重置其状态、暂停标记或次数。任务执行租约默认 30 秒，随机 token 与有效期共同约束结果写入；旧实例不能覆盖新实例的结果。

创建任务时先在事务外完成 Redis/MySQL 预检，再通过单条短事务锁定失败记录、复核内容校验值并幂等保存任务。Redis 故障不会让批量预检长期占用数据库连接或失败记录锁；并发创建靠失败记录行锁和任务唯一键合并。

Redis Lua 使用同一 `{dispatch}` 哈希槽，原子维护集群共享令牌桶和同订单冷却键。默认共享 2 次/秒、同订单冷却 10 秒，自动恢复、候补后台投递与人工重放共用预算。普通用户首次抢券提交继续走原入口限流。存在人工恢复任务时，自动补投不另行投递该订单；原有到期取消及库存释放仍正常运行。Redis 不可用时后台发送也不放行。

每次发送前先持久化尝试次数和 UNKNOWN 投递标记。确认成功只进入 VERIFYING，发送超时也进入 VERIFYING，均继续查询 MySQL。默认最多三次主动重放投递；达到上限后停止发送，继续等待原消息结果或原预扣期限到期。它不是 Broker 原生消费重试次数的替代配置。

暂停只停止后续发送，已经投递的消息仍可能成单。暂停中的任务继续核对终态，因此不会把已经完成的订单长期显示成未处理。网络 I/O 与 Broker 调用不放进任务的 MySQL 更新事务；发送器和归档器各有独立单线程、零等待队列，不占用共享定时线程执行网络调用。

死信经常已经超过原预扣期限，这类记录用于审计和核对；人工恢复同样可以处理尚在有效期内的早期消费失败记录。系统不会为了重放旧死信而重新预扣库存或重新生成订单。

## 数据与迁移

| 对象 | 用途 |
|---|---|
| `tb_core_message_failure` | 原失败消息、内容校验、重复观测、死信来源 |
| `tb_core_replay_task` | 幂等任务、操作人、暂停、租约、次数和确认/终态结果 |
| `tb_core_reconcile_cursor` 中的 `DLQ:` 记录 | 死信队列归档检查点与扫描租约 |
| `tb_core_schema_revision` 中的 `recovery_v1` | PREPARING/READY 增量迁移标记 |

生产 SQL 全部通过 MyBatis-Plus。普通查询使用 BaseMapper/Wrapper，行锁、条件写入和检查点推进使用 Mapper XML；启动建表使用私有 `CorePhysicalDatabase` 工厂。首次新版启动增量创建两张表，不导入原初始化 SQL。迁移标记 READY 后历史表缺失会拒绝启动；`schema-mode=validate` 只校验，不创建表。

## 监控采集

应用使用现有 Micrometer/Actuator，记录正常与恢复链路的发送结果、消费结果、重试、耗时、结算失败、共享预算拒绝和归档缺口。正常消费耗时启用直方图，供 Prometheus 计算 P95。业务 ID 仅用于日志关联，不作为指标标签。

RocketMQ 5.3.2 Broker 自带 Prometheus 导出器，`metricsExporterType=PROM`，端口默认 5557；本轮直接使用该能力，不另建 Exporter JVM。消费等待数、在途数、延迟与死信指标来自 Broker。官方说明：https://rocketmq.apache.org/docs/observability/01metrics/

Prometheus 在 Windows 开发机运行，监听 `127.0.0.1:9090`，保留两天、最多 256MB 时序数据；CentOS 继续运行原服务。提供八条采集失败、正常消费重试/P95、消费组延迟、死信和结算异常告警规则，可在 Prometheus Alerts 页查看；未配置向外部人员发送告警。

`/actuator/prometheus` 使用独立 Bearer 采集密钥，绕过浏览器登录态和 Redis 刷新链路。未配置密钥时返回 503，错误密钥返回 401；URL 参数不接受密钥。准备脚本生成的密钥在 `.work/monitoring` 下，不写入日志或管理接口。应用通过三个常见启动目录的可选外部配置导入读取它，仍使用原 core profile；也可用 `XYQG_METRICS_TOKEN` 显式覆盖。

管理页显示当前实例自启动以来的累计指标；集群趋势、分位数与 Broker 队列指标在 Prometheus 查看。未出现过的消息类型可能尚无对应时间序列，不用零值伪装采集成功。

最后阶段增加客户端接收后等待、事务外层、流水加锁、预扣校验、条件扣库存及结算阶段耗时，运维页同时展示 Hikari 原生连接获取、等待和超时指标。各阶段包含关系、准确口述与隔离基准命令见[阶段观测与最终验收](final-acceptance.md)和[实现范围核对](project-scope.md)。

## 部署

先停止 IDEA 后端，再将下面脚本上传至原部署目录：

```powershell
Set-Location -LiteralPath 'E:\computerlearn\code\xyqg'
scp .\deploy\rocketmq\enable-recovery.sh root@192.168.182.101:/root/xyqg-core-rocketmq/
```

在 CentOS 执行一次：

```bash
bash /root/xyqg-core-rocketmq/enable-recovery.sh 192.168.182.101
```

脚本校验原容器和绑定配置，备份后启用 Broker 原生指标，必要时重启一次原 Broker；失败会恢复原配置并尝试启动原服务。随后幂等创建独立重放 Topic、消费组和死信读取组，不重建容器，不清数据卷。

在 Windows 执行：

```powershell
.\deploy\monitoring\start-windows.ps1 -Download
```

脚本从 Prometheus 官方稳定发行版下载 Windows 压缩包，并核验官方 SHA-256，生成采集配置和独立密钥，再由 promtool 检查配置与告警规则，最后隐藏启动 Prometheus。重复启动可省略 `-Download`；9090 已被占用时保留原进程并提示检查。

之后重新启动 IDEA 后端。无需重跑初始化 SQL，也无需升级 HotKey。Prometheus 在 `http://127.0.0.1:9090/targets` 检查两个采集目标；有权限的维护账号访问 `http://localhost:5173/operations`。需要手动停止 Prometheus 时，先核对 `.work/monitoring/prometheus.pid` 指向本项目的进程后再停止。

## 验证

```bash
mvn clean package
python scripts/test-core-lua.py --redis-server /path/to/redis-server
node scripts/test-core-ui.mjs
node scripts/test-waitlist-ui.mjs
node scripts/test-reminder-ui.mjs
node scripts/test-recovery-ui.mjs
cd xyqg-vue3
pnpm build
```

新增隔离数据库用例验证消费确认与业务终态分离、重复消费、取消竞争、发送确认丢失、租约接管、暂停与恢复、次数上限、消息冲突及归档页与游标同时回滚。接口用例验证维护权限、参数绑定、ID 精度及采集独立鉴权；真实 Redis Lua 用例验证共享额度、订单冷却与并发原子性。

这些测试不代表容量压测结果。真实联调采用独立随机测试库、Redis 前缀、Topic 和消费组，验证前后比对原订单及库存快照。

独立真实环境验证命令（密码通过环境变量传入，默认只操作随机测试库及带唯一标识的 MQ/Redis 资源）：

```bash
python scripts/test-recovery-mysql.py --host 192.168.182.101 --username root
python scripts/test-recovery-broker.py --host 192.168.182.101 --username root
```

需要 `XYQG_MYSQL_CHECK_PASSWORD`；Redis 设置密码时还需 `XYQG_REDIS_CHECK_PASSWORD`。MySQL 用例运行与隔离回归相同的事务及当前月表路由。Broker 用例采用独立 Topic 和消费组调用真实生产组件，验证重放、重复投递、取消后的迟到消息，以及真正进入死信后的归档。资源清理状态写在 `.work/recovery-mysql/resources.properties` 和 `.work/recovery-broker/resources.properties`；只有核验成功才报告 REMOVED，进程被强制中断时须按文件里的唯一标识检查临时资源。

2026-11-30 验证结果：224 项 Java 测试、63 项真实 Redis Lua 测试、58 项前端行为测试及前后端构建通过；23 项真实 MySQL 事务与分表用例通过。真实 RocketMQ 演练确认重复重放只扣一次库存、取消后的迟到消息不重新成单、实际死信按页归档成功。测试资源已核验移除，原订单及库存的前后快照 SHA-256 一致。Prometheus 配置与八条告警规则通过 promtool 校验。

新版在 IDEA 启动后，业务库 `recovery_v1` 增量迁移已确认为 READY，两张新增表均为 InnoDB。15 项真实 HTTP 检查通过，覆盖维护与普通账号权限、游标查询、不可重放项拒绝、前端代理、独立采集密钥及原订单查询；临时登录会话已清理。应用和 Broker 两个 Prometheus 目标均为 UP。前端同时兼容项目的数字字符串响应，格式化指标耗时前只将统计数值转换为 Number，业务编号保持字符串。


## 告警规则验证

RocketMQ 5.3.2 内置 Prometheus Exporter 实际暴露的消费延迟名称为 `rocketmq_consumer_lag_latency_milliseconds`，单位毫秒。`XyqgConsumerLag` 限定 job=xyqg-rocketmq 和本项目消费组，超过 30000 毫秒持续两分钟触发。

在 deploy/monitoring 目录执行 `promtool check rules alerts.yml` 和 `promtool test rules alerts.test.yml`。行为测试覆盖持续高延迟、阈值边界、短时尖峰及其他消费组，避免只有语法正确却未命中实际指标。更新运行目录中的规则后，重启对应 Prometheus 进程以加载；仅修改模板文件不会改变已加载规则。

首次克隆后的部署与配置顺序见[首次部署](getting-started.md)。
