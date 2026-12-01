# 售罄候补与库存回流

项目路径为 `E:\computerlearn\code\xyqg`。沿用现有 MySQL、Redis、RocketMQ、HotKey；本次没有新增业务表，不需要重跑初始化 SQL。后端仍在 IDEA 运行 `XyqgApplication`。

## 报名与分配

库存售罄后，登录用户可在商铺页或活动详情页加入候补。两处页面共用候补组件，支持报名、名次、刷新、退出和领取结果。报名复用活动状态、会员资格与三维限流；已有领取请求的用户直接返回原结果。报名不扣库存、不创建 MySQL 订单。重复报名返回原 registrationId 和当前名次。

报名时预生成原订单号、traceId，registrationId 取该 traceId。分配库存时才写 RESERVED 预扣，并以 Redis 时间设置 reservedAtMs 和 120 秒处理有效期。数据库订单的 create_time 仍按原 Snowflake 发号时间写入，因此候补订单的 ID 月份及创建时间对应报名请求时间，真正分配时间单独保存在 allocatedAtMs；跨月消费继续使用原 ID 路由。

每张券的结构共享 `xyqg-core:seckill:{券ID}:` 前缀：

| 后缀 | 类型 | 内容 |
|---|---|---|
| wait:queue | ZSet | userId 按递增报名序号排序 |
| wait:members | Set | 正在排队的用户，防止重复报名 |
| wait:state | Hash | userId 对应当前报名、状态、请求 ID 和分配时间 |
| wait:sequence | String | 递增报名序号 |

订单、用户占用、预扣记录和 pending 恢复队列继续使用现有四个键。所有状态变更集中在 `lua/core/state.lua`，替代原 reserve/settle/restore-pending 三个入口，避免重复维护规则。

MySQL 已持久化取消且核实没有正式订单后，结算 Lua 可以在同一次原子执行中结束原预扣、清理原占用、选择队首、为候补建立新预扣及 pending 成员，并移出候补队列。成功转交时可用库存不变；没有可分配候补时才加回一份库存。原流水已 RELEASED 的重试不会再分配下一位。

候补队列存在时，新的直接抢券请求不能绕过队列领取回流库存；已受理请求的查询和幂等重试仍返回原结果。队列清理每次最多检查 16 位，后台每轮只访问一张券、最多分配 5 次，避免长 Lua 或无界扫描。

Lua 成功后，沿用原 RocketMQ topic 和消息格式发送新预扣。进程在发送前退出、响应丢失或发送结果未知时，原 ID 和 pending 成员已保留，现有恢复任务继续补投。消费端再次核验候补活动及会员资格，再进入原 MyBatis-Plus 同库事务；明确失去资格则持久化取消并继续释放，数据库/缓存暂时故障则回滚重试。

## 查询、退出和页面

接口均从登录上下文获取用户身份，不接受客户端 userId 作为操作身份：

- `POST /voucher-order/core/waitlist/join`：voucherId。
- `GET /voucher-order/core/waitlist/current/{voucherId}`：查看自己的当前报名。
- `POST /voucher-order/core/waitlist/cancel`：voucherId、registrationId。

WAITING 可以退出；已经分配时返回原领取请求，不会误报退出成功。旧 registrationId 不能删除重新报名后的记录。前端展示排队名次、手动刷新、退出和领取结果；有界轮询到期只停止查询，不取消报名。报名响应丢失先查询原记录，不自动重复报名。较早的查询响应不能覆盖已经完成的退出。

候补名次表示当前排队顺序，不承诺一定分配成功。已分配请求最终以数据库订单结果为准。

## 配置和异常

`seckill.waitlist.enabled=true`、capacity=1000、allocation-batch-size=5、recovery-delay-millis=1000。enabled 关闭新增报名；已有报名的查询、退出、分配和恢复继续运行，避免遗留队列阻挡库存。

元数据暂时不可用或候补结构损坏时，已证明安全的原订单释放仍可归还库存；队列优先门控保留，后台在恢复后继续分配。队列结构损坏记录活动级 WAITLIST_STATE_INVALID；已分配候补的终态损坏按原订单、traceId、用户单独记录，subject 为 terminal。诊断写入失败时保留数据库同步重试标记，已经完成的 Redis 结算不会再次释放库存。

终态对账使用只读 Lua 按原流水直接核验候补记录、状态、分配时间和队列成员关系；队列为空不能证明该记录已修复。已取消报名后来被合法新报名替代时，仅核验新报名，不修改或删除它。无法证明一致的记录继续保持 MANUAL，不删除坏键、不猜测历史、不从 MySQL 覆盖 Redis 库存。

两个页面的订单查询使用每张券的请求版本，迟到响应返回当前已接受的结果。订单与候补结果按完整订单号双向同步，取消结果不会写到重新报名后的另一张订单；同步同时使旧候补查询失效。

候补及预扣不设置自动删除未完成记录的 TTL。Redis 历史整体丢失时，不保证能恢复尚未分配的报名；原有库存初始化防护继续停止无凭据重建。

## 验证命令

```bash
mvn clean package
python scripts/test-core-lua.py --redis-server /path/to/redis-server
python scripts/test-waitlist-integration.py --redis-server /path/to/redis-server
node scripts/test-core-ui.mjs
node scripts/test-waitlist-ui.mjs
cd xyqg-vue3
pnpm build
```

组合联调脚本读取 Maven Surefire 生成的真实测试 classpath，启动自己的随机端口 Redis，并使用 H2、真实 MyBatis-Plus、Spring 事务代理及月表路由。它验证取消转交、Lua 响应丢失后的恢复、资格变化后的再次转交、空队列中损坏终态的发现与核验，以及重复/迟到消息和最终库存守恒；不会连接虚拟机业务数据库。发送器使用 JSON 往返模拟消息传输，不将该结果作为真实 Broker 端到端压测结论。

## 本轮验收记录（2026-11-25）

- 151 项 Java 测试、43 项独立真实 Redis Lua 测试、22 项前端行为测试通过，17 个 Maven 模块打包及 Vue 生产构建通过。
- 3 组隔离组合验证通过：正常转交、Lua 响应丢失恢复、资格失效后转交下一位；均使用真实 Redis、MyBatis-Plus 和 Spring 事务，发送器采用 JSON 往返模拟。
- 同步修复错月订单漏检、非法处理状态漏检、损坏 Redis 键阻塞活动扫描及 Snowflake 租约参数溢出校验四处边界问题。
- IDEA 新版的功能标记、登录后的候补查询、未登录拦截、原订单查询，以及两个页面经 Vite 提供的候补组件均验证通过。五个对账扫描检查点继续推进且无扫描错误，发号节点 owner 保持一致、租约有效、时间围栏持续推进。
- 真实 MySQL 的两张券库存、三张订单、处理流水、用户索引、月份目录和迁移记录，升级前后完整快照逐字节一致。真实环境仅做查询与状态观察，没有额外领券或报名候补，没有重跑初始化 SQL。
- 尚未在虚拟机驱动真实候补消息经 RocketMQ Broker 的完整转交，也未执行容量压测；上述隔离测试与只读检查不作为这两项的通过结论。

## 边界修复验证（2026-11-26）

- 修复候补终态异常漏报：结算返回队列异常与终态异常两个独立字段；无活动窗口时同样处理完整返回值。终态异常关联原订单及用户，诊断落库失败保留同步重试。
- 新增只读终态核验，PROCESS 扫描可以发现已同步订单对应的损坏候补状态。空队列、记录缺失、状态不符均不能作为修复成功；合法重新报名不会被旧订单核验覆盖。
- 两个页面共用的订单查询增加请求版本校验；取消结果与候补记录按订单号同步，同时阻止旧查询或旧取消响应覆盖新报名订单。
- 156 项 Java 测试、49 项独立 Redis Lua 测试、30 项前端行为测试通过；17 个 Maven 模块打包及 Vue 生产构建通过。
- 4 组 Redis、MyBatis-Plus 与 Spring 事务组合验证通过，新增空队列终态损坏场景，验证异常幂等记录、MANUAL 保留、核验解决及库存守恒。消息发送器仍为隔离模拟，不代表真实 Broker 端到端测试。
- 本次无需变更数据库表或升级虚拟机 Worker。真实运行检查等待虚拟机恢复连接。
