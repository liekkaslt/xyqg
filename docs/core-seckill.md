# 秒杀异步下单与恢复

新目录部署请按 [E 盘项目与 CentOS 7 部署指南](centos7-deployment.md) 操作；当前连接虚拟机 192.168.182.101，后端从 Windows IDEA 启动。

当前默认启用 core 配置并使用新交易流程，连接信息统一写在 application.yml。
当前保留一次性令牌，并已接入订单月表、候补购券、开售提醒和受控重放。支付及成单后退款不在当前范围。

## 准备与启动

需要 JDK 17+、Maven 3.6.3+、Node.js、pnpm、MySQL 8、Redis 和带 Proxy 的 RocketMQ 5。
Java SDK 固定为 rocketmq-client-java:5.0.8，连接 Proxy 的 8081 端口，
不是 NameServer 的 9876 端口。Topic 和消费组应先在集群中创建：

    Topic: xyqg-core-orders（普通消息 NORMAL）
    Consumer group: xyqg-core-order-consumer

1. 将 sql/core/01_schema_and_demo.sql 导入一个**空的专用测试库** xyqg_core。
   脚本不删除原项目数据库，不迁移历史用户和订单；提供原项目店铺数据和店铺 1 的
   900001 测试券（100 张，导入时起一天有效）。不要反复向已有业务数据的库导入。
2. 检查 xyqg-core-service/src/main/resources/application.yml 中的连接：

       spring.datasource.url: jdbc:mysql://192.168.182.101:3306/xyqg_core?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8
       spring.datasource.username: root
       spring.datasource.password: 使用自己的实际密码
       spring.data.redis.host: 192.168.182.101
       spring.data.redis.port: 6379
       spring.data.redis.password: 空字符串
       seckill.core.endpoints: 192.168.182.101:8081

   以上是配置项路径示意，修改现有 YAML 对应字段即可。
   MySQL 的远程 root 账号需要允许 Windows 使用配置中的密码登录。
   当前不依赖 CORE_* 环境变量，也不需要新建应用账号。
   seckill.core.ssl-enabled 默认 false。

3. IDEA 直接运行 org.javaup.XyqgApplication；当前 IDEA 2023.3 的项目/模块 SDK、Maven JDK 和运行 JRE 统一使用 azul-17（JDK 17.0.14），语言和字节码目标为 17。
   默认已启用新流程，不需要额外启动参数。也可在项目根目录构建并运行新 JAR：

       mvn -DskipTests package
       java -jar xyqg-core-service/target/xyqg-core-service-0.0.1-SNAPSHOT.jar

4. 在 xyqg-vue3 目录执行 pnpm install --frozen-lockfile、pnpm dev。
   登录后打开店铺 1。前端通过 /voucher/core-mode 读取核心能力后使用当前交易接口。
   测试短信登录沿用原项目行为，验证码由原项目登录服务输出到后端日志。

## 交易接口

除模式查询外，以下交易接口均从登录态获取用户 ID。

| 方法与路径 | 参数 | 返回 |
|---|---|---|
| GET /voucher/core-mode | 无 | 是否启用核心模式 |
| GET /voucher-order/seckill/token/{voucherId} | 券 ID | 默认 30 秒有效的一次性凭证 |
| POST /voucher-order/core/submit | voucherId, accessToken | orderId, voucherId, status, deliveryStatus |
| POST /voucher-order/core/result | voucherId, orderId | 当前状态与取消原因 |
| GET /voucher-order/core/current/{voucherId} | 券 ID | 当前用户该券的请求，或最近一次持久化结果 |
| POST /voucher-order/core/cancel | voucherId, orderId | 取消待处理请求后的实际状态 |

ID 在 HTTP 与消息 JSON 中使用字符串，避免 JavaScript 和 Lua 的数值精度丢失。
PROCESSING 表示正在处理，CREATED 才表示成单，CANCELED 表示本次请求已取消。
deliveryStatus=CONFIRMED 只代表收到了 Broker 确认；UNKNOWN 保留原预扣，后台重试。
HTTP 结果丢失时前端查回原请求；轮询停止不会取消订单。

## 事务与恢复

- 库存、成功订单、tb_order_process 使用同一物理 MySQL 数据源。启动时检查数据源及必需字段。
- 消费者和取消任务按原 order_id 幂等初始化并锁定处理记录。
  只有 PENDING 才能成单或取消。扣正式库存、写订单、推进 CREATED 在一个事务提交。
- 事务提交后调用 Redis Lua。成单对应 CONFIRMED；取消对应 RELEASED。
  释放仅对 RESERVED 生效，且只删除仍指向原流水的用户占用。
- Redis 使用独立命名空间 xyqg-core:seckill:{券ID}:...：
  String 库存、Hash 用户占用与流水、ZSet 待恢复流水。
  业务有效期与 Redis TTL 分开：未完成流水没有自动删除 TTL。
- 后台每轮检查一张券、最多一批流水，并修复数据库中尚未同步 Redis 的终态。
  重发沿用原订单号和流水号；重复投递不会重新扣正式库存。
  多实例可能重复补投，正确性由数据库行锁、主键和 Lua 终态控制保证。
- 首次库存初始化先在 MySQL 持久化标记，再初始化 Redis。初始化间隙宕机、
  已初始化库存丢失或释放流水缺失时，采取停止受理/保留待核对任务，
  **不直接从 MySQL 库存覆盖 Redis，也不猜测退款数量**。
  不无凭据自动重建丢失库存；历史订单迁移按订单月表说明执行。
- 已移除旧 Kafka 下单、旧抢券/取消/对账、旧库存 Lua 和提醒消费者；不再提供旧交易模式。
  保留当前 RocketMQ 交易、活动查询、月表路由和锁/缓存/限流工具；提醒使用 RocketMQ 定时消息及持久任务。
- 确认、释放、恢复队列均校验原 traceId、订单、用户、活动、数量及时间。
  释放只接受合法的非负整数库存，并预先检查所有可写键类型，避免 Lua 运行错误后的部分写入。
- 发号采用[固定节点与独占租约](snowflake-node-lease.md)，保留原订单号位布局；租约失效停止发号。

一次性令牌只在新提交时核销。已有占用的重试直接返回原请求，
消息补投、消费重试和补偿不重新申请或核销凭证。
申请凭证和提交的三维限流额度相互独立；默认不信任客户端转发 IP 头。


## 当前保障与验证

成功订单、用户索引、处理流水和正式库存采用同库事务。订单主键及处理流水保障同一原订单幂等；跨订单的数据库购券资格唯一约束按原决定暂缓。Redis 用户占用继续承担入口的一人一券校验。

完整接口、脚本和运行边界见[项目首页](../README.md)、[实现范围](project-scope.md)、[订单月表](order-monthly.md)、[候补购券](waitlist.md)、[提醒](reminders.md)及[受控恢复](recovery-monitoring.md)。开发环境的真实链路、故障演练和有界并发测量见[验收结果](final-acceptance-results.md)，最新清理回归见[整体检查](cleanup-review.md)。
