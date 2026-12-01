# 最后阶段：阶段观测、性能取样与故障演练

本轮保留原订单号、Redis 原流水、条件扣库存、MyBatis-Plus 数据访问和同库事务。新增消费阶段计时与连接池指标展示，修正回源合并的结果发布竞态，并提供可重复的真实中间件测试工具。

本次实测数字与清理状态见[实际验收结果](final-acceptance-results.md)。

## 指标口径

| 指标 | 真实测量范围 |
|---|---|
| `seckill.core.consume.client.wait.duration` | SDK 5.0.8 消息解码时间到业务回调入口的墙钟差；区分首次/重复投递，包含客户端缓存和本地重试等待，不能称为纯线程池排队 |
| `seckill.core.consume.stage.duration{stage="transaction"}` | 外层切面包围 Spring 事务拦截器，正常 MQ 回调中包括事务开始、方法体及提交/回滚 |
| `...{stage="order_lock"}` | 幂等初始化处理流水并锁定原订单，可能包含首次物理连接获取 |
| `...{stage="reservation_check"}` | 原 Redis 预扣校验 |
| `...{stage="stock_deduct"}` | 原 MyBatis-Plus 条件扣库存 SQL 调用 |
| `...{stage="settlement"}` | MySQL 事务返回后的终态复核、Redis 确认/释放以及同步状态更新 |
| `hikaricp.connections.acquire` | Hikari 原生成功获取物理连接的耗时；覆盖实例共享物理池的全部请求 |
| `hikaricp.connections.pending/active/timeout` | 原生连接等待数、使用数及获取超时计数 |

阶段指标使用 `lane=normal/replay` 和固定阶段名称；`result=returned/threw` 表示方法返回/抛异常，不能直接当成成单/取消结果。Redis 结算方法内部保留补偿任务后也会正常返回，应结合 `seckill.core.settlement{result="pending"}` 判断。

SDK 测量边界依据固定版本的 [MessageViewImpl](https://github.com/apache/rocketmq-clients/blob/java-5.0.8/java/client/src/main/java/org/apache/rocketmq/client/java/message/MessageViewImpl.java) 和 [ConsumeService](https://github.com/apache/rocketmq-clients/blob/java-5.0.8/java/client/src/main/java/org/apache/rocketmq/client/java/impl/consumer/ConsumeService.java) 实现核对，不使用反射修改 SDK 执行器。

事务、流水锁和连接获取存在包含关系，不能相加计算总耗时。当前不改造 SDK 内部执行器，也不把消息创建至消费的全链路年龄当成线程池排队。SDK 时间不可用或出现负差时不补造零值，而是增加测量缺失计数。

管理页中，Timer 的次数/总耗时是累计值，`max` 是 Micrometer 滚动窗口最大值；空闲一段时间后窗口最大值可能归零，不能把它当作整次运行的历史最大值。性能报告中的请求样本 `max` 来自保留的样本数组，是该轮样本最大值；`observedTimers` 则是跨预热、基准及故障场景的指标快照。

业务编号只用于日志。Micrometer 不增加订单号、用户号或异常原文等高基数标签。连接池继续使用原 Hikari 对象，ShardingSphere 的数据源元数据及事务路由保持原实现。

常用诊断查询在 [`diagnosis.promql`](../deploy/monitoring/diagnosis.promql)。先看 Broker 积压，再结合客户端等待、连接等待、流水锁、扣库存和事务耗时判断瓶颈。仅看到客户端等待增大，不能直接得出应增加消费者的结论。

## 缓存合并竞态修复

原 `ActivityReadGuard` 先完成共享 Future，再删除在途表项。请求线程被唤醒后，如果马上收到新版本通知并再次查询，可能复用尚未清理的旧完成结果；异常完成也可能挡住紧接着的重试。

现在先结束 loader 并删除属于自己的在途项，再发布结果或异常。超时等待者仍不会取消共享加载。新增用例通过阻塞清理动作精确复现顺序，不依赖短暂睡眠碰运气。现有缓存版本栅栏、Redis 锁与回源预算继续生效。

## 独立核心基准与故障演练

先构建项目：

```bash
mvn clean package
```

设置 `XYQG_MYSQL_CHECK_PASSWORD`，Redis 设置密码时还需 `XYQG_REDIS_CHECK_PASSWORD`，然后运行：

```bash
python scripts/run-final-acceptance.py --host 192.168.182.101 --username root
```

默认每轮 120 次请求，并发依次为 1、4、8；另有 96 个用户竞争 24 份库存的售罄检查。生产组件执行真实 Redis Lua → RocketMQ → MyBatis-Plus/ShardingSphere 事务 → Redis 结算。结果分别报告预扣到发送确认、预扣到结算的耗时分布，以及按物理结果核验后的唯一成单吞吐。

积压演练使用另一个独立 Topic：先确认 32 条消息已入队且尚无处理记录，再启动它的消费者，测量到 32 笔订单全部完成结算的时间。该时间包含消费者启动和分配队列的等待，报告不会将其描述为纯 SQL 执行速度。

该工具不包含 HTTP、登录、一次性令牌、入口限流和发号吞吐。它使用合法结构的隔离测试 ID。消息消费的 CREATED 计数包含幂等重复消息，不能直接当唯一成单数；报告按活动核对正式订单、用户索引、处理终态和两侧库存。

工具创建随机 `xyqg_test_final_<UUID>` 数据库、`it_final_<标识>` Redis 前缀、独立 Topic 和消费组；故障开关只存在于 `src/test`，不会打进生产 JAR。不会停 MySQL、Redis 或业务 Broker。

为缩短故障演练，隔离消费组设置为首个失败即可进入死信，测试重放预算设为 20 次/秒、同订单冷却 1 秒；这些参数只用于随机测试资源。生产消费组保留原 Broker 重试策略，应用主动恢复仍使用原来的 2 次/秒预算和 10 秒冷却。测试仅验证这些路径的状态与事务行为，不据此声称生产故障恢复耗时相同。

故障演练覆盖：

1. 在订单、用户索引和状态写入后注入异常，验证事务整体回滚，再从真实死信归档并受控重放。
2. 只对隔离测试连接池注入连接不可用，验证当时失败档案也无法写入；恢复后从真实死信补档并恢复。
3. 同一原订单真实发送三次，验证库存只扣一次、正式订单与索引各一条。
4. 先提交取消和释放，再真实发送迟到消息，验证不重新成单、不重复回补。

报告位于 `.work/final-acceptance/report.json`，资源清理状态位于同目录 `resources.properties`。只有核验临时库、Redis Key、MQ Topic/消费组都已移除，才输出 `FINAL_ACCEPTANCE_TEMP_RESOURCES_REMOVED`。若进程被外部中断，先核对清单，可运行同一工具的 `--cleanup` 清理该次随机测试资源；不要删除业务库或重跑初始化 SQL。

## 只读活动详情 HTTP 取样

新版 IDEA 后端启动后执行：

```bash
python scripts/benchmark-activity-http.py --requests 120 --concurrency 1,4,8 --qps 20
```

默认读取已有 900001 活动的详情，不领取优惠券、不清缓存。设置 `XYQG_METRICS_TOKEN` 时可附带实例缓存命中计数增量，令牌仅放在请求头，报告不保存令牌。

它固定供给速率为 20 次/秒，记录客户端新建连接、HTTP 读取和解析耗时。缓存计数是实例全局计数，可能包含其他查询。报告位于 `.work/final-acceptance/activity-http.json`。

预检与预热单独记录。冷加载暂时超过活动查询等待预算时，工具只对明确的“查询繁忙”作有界重试；缺失活动、响应编号错误或其他异常不会跳过。正式取样的失败仍计入错误并使验收不通过，不通过放宽后端等待预算来消除错误。

两种取样都不能代表生产环境饱和容量，也没有无缓存/旧版本同条件基线，因此不计算“提升 X%”。报告必须连同并发、样本数、硬件背景和测量范围一起说明。

## 启动与验收

无需新增中间件或手动执行 SQL。同步代码后在 IDEA 重启一次后端，以加载切面、阶段直方图及连接池直方图；已有运维页面增加阶段名称、物理池指标和口径说明。对比改造前后的原订单库存快照，验证维护权限与 Prometheus 采集仍正常。
