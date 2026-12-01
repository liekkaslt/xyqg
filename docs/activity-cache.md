# 热点活动详情查询缓存

本轮在 `E:\computerlearn\code\xyqg` 完成。后端仍从 Windows IDEA 启动，MySQL、Redis、RocketMQ 和 HotKey Worker 放在 CentOS 虚拟机。

## 已实现的查询链路

`GET /voucher/{voucherId}/detail` 只查询活动元数据，库存使用独立的 `GET /voucher/{voucherId}/stock`。抢券入口也复用这份活动元数据。

1. 每次访问在进程内累计计数，后台每 200ms 批量上报 JD HotKey Worker。只有收到 Worker 的热点推送，活动才获准进入 Caffeine；普通活动只进入 Redis。
2. Caffeine 命中直接返回，不访问 Redis、不申请分布式锁。公开详情接口跳过登录态续期，携带登录令牌也不会使本地命中额外访问 Redis。
3. 本地未命中先读 Redis，随后检查发布中的活动集合、布隆过滤器和空值缓存。布隆过滤器尚未完成预热时，允许受限回源，避免把合法活动误判为不存在。
4. 同一实例的相同活动请求共享一个 `CompletableFuture`。重建由有界线程池执行；跨实例通过 Redisson 锁和锁内再次检查缓存，减少重复回源。
5. 请求最多等待 80ms，超时返回“繁忙”，后台加载继续。线程池、队列、MySQL 查询超时和每实例 20 QPS 的回源额度约束降级流量。Redis 故障时短期开启回源保护，不无限制直查数据库。

默认本地 TTL 为 10 秒，采用写入后过期；Redis TTL 为 300 秒加 0～60 秒随机量；空值 TTL 为 30 秒。它们是功能验证参数，尚未完成容量压测。

## 发布、修改与缓存一致性

新增 `tb_seckill_voucher.detail_version` 和 `tb_activity_cache_task`。

- 发布前先将活动 ID 放入 Redis 待发布集合。MySQL 在同一事务中写入活动及 `BLOOM` 任务；后台将 ID 加入布隆过滤器、推进缓存版本、发布通知，最后移除待发布标记。这个窗口内的查询会跳过布隆和空值拦截。
- 活动展示信息修改携带 `expectedVersion`。数据库锁定活动并检查版本，在同一事务中更新元数据、递增版本并写入 `INVALIDATE` 任务；旧版本提交会失败。
- 后台任务重试处理 Redis 版本推进、缓存删除和 Pub/Sub 通知，成功后才将任务标记为 `DONE`。通知携带活动 ID 和版本，两个实例各自清理旧本地缓存。
- Redis Lua 和本地版本屏障阻止旧查询结果在失效之后重新覆盖新版本；重复、乱序任务不会降低版本。
- Pub/Sub 不提供消息持久化，断连期间可能错过通知。固定 10 秒的本地 TTL 提供补充收敛，不能宣称修改后所有请求立即强一致。
- 发布中途宕机遗留的标记有后台检查。只有数据库成功确认活动存在或不存在后才清理；数据库不可用时保留标记。

维护接口为 `POST /activity-admin` 和 `PUT /activity-admin/{voucherId}`。原项目没有独立管理员角色体系，使用 `activity.cache.manager-user-ids` 白名单授权。本地配置已按用户授权加入维护账号；其他环境应指定自己的维护账号，空名单会关闭维护接口。接口使用该账号的登录令牌，没有新增数据库账号。

修改接口只支持标题、副标题、规则和展示金额。库存、活动时间、参与资格需要单独的业务变更协议，当前不通过这个接口修改。

## 库存与抢券

库存、用户占用、预扣流水、订单状态不进入详情缓存。

- 库存接口优先读核心抢券 Redis 库存；尚未初始化的活动可以展示数据库初始库存。
- 已初始化活动的 Redis 库存缺失时返回 `available=false`，不会用 MySQL 数字直接覆盖或重建预扣库存。
- 抢券成功、取消或重新查看结果后，前端调用库存接口更新展示，不需要整页刷新。
- 本轮继续保留一次性令牌、Redis Lua 原子预扣、RocketMQ 异步投递、数据库条件扣减和订单号幂等。
- 没有新增之前暂缓的数据库用户限购约束；Redis 占用数据丢失后的跨订单限购仍是既有边界。

## 前端

店铺券卡新增“查看活动详情”，路由为 `/voucherDetail/:id`，例如：

    http://127.0.0.1:5173/voucherDetail/900001

详情页展示规则、参与条件、活动时间、金额及独立查询的库存。登录用户可以直接抢券、查看结果、取消待处理请求。它与店铺页面复用 `useCoreSeckill.js`，保持丢失响应后查回请求、状态轮询及库存刷新行为一致。冷缓存“繁忙”最多自动重试 3 次，并提供失败后重新加载入口。

## 旧代码处理

已删除：旧活动详情本地缓存及其 Kafka 失效消息、生产者、消费者和死信消费者；废弃的 Redis Stream 抢券实现、V1 演示代码和对应 Lua；启动时清缓存、重置库存和自动改活动时间的演示初始化器。

核心链路已拆出独立的活动查询入口、券列表/令牌入口和会员资格校验。旧 `VoucherOrderServiceImpl`、Kafka 下单、旧取消与对账入口及提醒消费者已删除；活动元数据适配器只委托当前缓存服务。

月份分表、订单路由、通用锁、限流、延迟队列及候补相关结构暂时保留，供后续改造复用。保留代码不代表这些旧流程已与新交易链路接通，也不保证关闭核心模式就能恢复原演示系统。

## 部署

- 当前测试数据库已经执行过 `sql/core/02_activity_cache.sql`，升级前后测试券 900001 的库存均为 98，原订单共 2 笔。不要重导 `01_schema_and_demo.sql`。
- 新环境已有核心库时执行 `02_activity_cache.sql`；只有空库才使用 `01_schema_and_demo.sql`。
- HotKey 首次安装与开机自启见 [HotKey 部署步骤](../deploy/hotkey/README.md)。Worker 不可用时详情查询仍可走 Redis，只是不会识别新热点并加入本地缓存。
- 2026-11-24 已在现有 CentOS 成功安装：Worker 为 enabled/active，etcd 容器为 restart=always/running，Windows 到 11111 端口连接通过。
- IDEA 重新加载 Maven 后重新运行 `XyqgApplication`。活动缓存参数在 `application-core.yml` 的 `activity.cache` 下；Worker 默认跟随 `xyqg.middleware-host`，未配置时为 `127.0.0.1:11111`，已有环境的地址由本地 `application.yml` 保留。

## 验证记录（2026-11-24）

- 21 模块构建和可执行 JAR 打包通过；41 项 Java 测试通过，其中 23 项覆盖新活动缓存/写入/HTTP/HotKey 行为，另外 18 项覆盖原抢券和一次性令牌。
- 10 项原抢券及 6 项缓存真实 Redis Lua 测试通过；10 项前端行为测试及 Vite 生产构建通过。
- 在临时 8086、8087 两实例连接真实 MySQL、Redis、RocketMQ，使用真实 JD HotKey Worker 验证热点推送。两实例各连续 40 次读取均命中 Caffeine，Redis 和数据库读取指标均未增加。
- 独立未开抢测试活动 ID 为 `2124918036988190721`，测试库存 17。修改到版本 2 后，两实例在约 547ms、563ms 看到新标题，早于 10 秒本地 TTL；旧版本修改被拒绝。该活动保留在测试库中，没有领取它。
- 原券 900001 库存仍为 98，未新增原券订单。完整联调结果保存在 `.work/activity-cache-live-test.json`。
- 用户从 IDEA 启动新版 8085 后端后，已再次验证真实虚拟机 Worker 推送，连续 40 次详情请求命中本地缓存，Redis/数据库读取次数未增加。原订单 `2124871566662574081` 仍为 CREATED，前端代理请求通过，结果见 `.work/activity-cache-idea-verified.json`。
- 浏览器实测详情页正确展示库存 98、规则和活动时间；原页面用户的订单 `2124887233478537218` 可以打开成功结果弹窗。已修复原项目将 null 序列化为空字符串时，详情页会员条件出现空白的展示问题。截图 `.work/activity-cache-verified.jpg`。
- 以上为功能与一致性联调，不是高并发容量压测结果。

可复跑的检查：

```text
mvn "-Dtest=Core*Test,Activity*Test" "-Dsurefire.failIfNoSpecifiedTests=false" test
python scripts/test-core-lua.py --redis-server /path/to/redis-server
python scripts/test-activity-cache-lua.py --redis-server /path/to/redis-server
node scripts/test-core-ui.mjs
```

`scripts/test-activity-live.py` 只应对两个配置了维护账号的临时实例运行；它每次新增一张独立未开抢活动，不会抢券。运行前先按 HotKey 部署说明启动 Worker，并将临时实例指向对应 Worker。

## 库存回源与热点恢复修复（2026-11-24）

- 新增 `ActivityReadGuard`，让活动详情和库存查询共用回源令牌桶、有界加载线程池和 Redis 故障保护状态。两个接口各自按券 ID 合并正在进行的查询，不缓存实时库存数值。
- 库存查询移到 `ActivityInventoryQueryService`。Redis 异常或熔断时返回暂不可用，不回源 MySQL；正常未命中时检查待发布集合、布隆及空值缓存，再申请共享回源额度。未初始化活动可以读取初始库存；已初始化活动缺失 Redis 库存仍返回不可用。查库后复查 Redis，避免展示初始化期间的旧值。读取过程不初始化或重建预扣库存。
- Worker 为已判热的活动保存最多 10000 个有效快照。在现有 TCP 握手时向新连接/重连客户端推送该应用的有效热点，无需新端口。快照重放和实时推送串行，防止旧快照跟在删除通知之后到达。
- 推送增加兼容字段 `ttlMillis`。客户端只保留剩余有效期，并以本地单调时钟判断过期，避免重连后把即将过期的热点再延长 60 秒。没有该字段的旧推送仍按原配置处理。
- 新增库存指标 `activity.inventory.requests`，区分 Redis 命中、数据库回源、合并、繁忙、异常及已初始化库存缺失；原详情指标保留。

本轮通过 55 项后端 Java 回归和 6 项 Worker 回归，21 模块打包通过。真实 TCP 验证新客户端不发送查询计数也能收到已有热点，并且再次连接时 TTL 继续递减。临时 8086 后端连接真实 MySQL/Redis/RocketMQ：库存仍为 98，原订单仍为 CREATED；100 次未初始化库存查询只有 15 次数据库读取，85 次请求加入已有加载，9 次响应因等待预算返回繁忙。该记录用于功能验证，不代表容量压测。

升级现有 Worker 见 [升级步骤](../deploy/hotkey/README.md)。升级完成后由使用者在 IDEA 重新运行后端。数据库无需增加字段或重导数据，前端继续使用原库存响应格式及不可用提示。

现有 CentOS Worker 已完成本次升级，SHA-256 为 `bd91ef260a9aac2cfe90550bcc3f3297686e315ff26a0e5642166f58bbbd29e5`，服务 active/enabled。升级脚本已修复 CentOS 7 不支持 `systemctl --value` 的兼容问题。真实 VM 快照 TTL 随新连接/重连递减；IDEA 8085 复查库存98、原订单CREATED、40次本地命中无额外Redis/数据库详情读取，前端代理通过。证据为 `.work/safety-hotkey-vm-verified.json` 和 `.work/safety-fixes-idea-verified.json`。临时测试进程已清理。

## 数据访问方式更新

核心数据访问现已统一为 MyBatis-Plus，普通 CRUD 使用 BaseMapper/Wrapper，复杂查询和迁移使用 Mapper XML；实现和验收记录见 [MyBatis-Plus 数据访问说明](mybatis-plus-data-access.md)。原事务、路由及缓存保护行为保留。
