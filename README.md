# XYQG

基于 Spring Boot 3、MyBatis-Plus、Redis、RocketMQ 和 Vue 3 的优惠券秒杀与热点活动查询项目。

工程名为 `xyqg`，启动类为 `org.javaup.XyqgApplication`。已有环境改名时保留本地连接和资源别名；具体范围见[工程改名与存量环境](docs/project-renaming.md)。

本工程基于黑马点评 Plus（hmdp-plus-master）学习改造，保留商铺、登录与探店笔记，围绕抢券交易增加可靠性和观测能力。原源码作者标识、Apache-2.0 LICENSE 及 HotKey 来源说明予以保留，见 [NOTICE](NOTICE.md)。

## 功能

- 秒杀：一次性凭证、活动/用户/IP 三维限流、Lua 原子预扣、RocketMQ 异步成单、MySQL 条件扣库存和同库幂等事务。
- 热点查询：京东 HotKey、Caffeine/Redis 多级缓存、布隆与空值缓存、同键加载合并、互斥重建和回源限速。
- 订单查询：Snowflake 独占节点租约、ShardingSphere 按月路由、用户订单索引和游标分页。
- 对账补偿：双向分批核对、持久检查点、原流水确认/释放、补投与异常隔离。
- 售罄候补：FIFO 排队、资格复核、库存释放与队首预扣原子转交，复用异步成单链路。
- 开售提醒：版本化计划、RocketMQ 定时唤醒与数据库到期扫描、持久消息中心和跨实例 SSE。
- 链路运维：Micrometer、Broker 内置 Exporter、Prometheus 告警规则、失败/死信归档和受控重放。

一致性边界、暂缓功能与测试口径见[实现范围](docs/project-scope.md)。开发环境取样不代表生产容量或提升比例。

## 环境与首次启动

| 环境 | 要求 |
|---|---|
| 后端 | JDK 17、Maven 3.8+ |
| 前端 | Node.js 22、pnpm 10.8.1 |
| 数据与消息 | MySQL 8、Redis 7、RocketMQ 5.3.2 |
| 热点服务 | HotKey Worker、etcd；Worker 构建目标为 Java 8 |
| 验证工具 | Python 3.10+；Lua 测试需要 redis-server |

首次安装先完成[部署与初始化](docs/getting-started.md)。已有环境直接核对配置并启动，保留原数据库、消息卷和 Worker。

在克隆后的根 pom.xml 所在目录执行：

```powershell
Copy-Item xyqg-core-service/src/main/resources/application.example.yml xyqg-core-service/src/main/resources/application.yml
```

编辑新生成的本地 application.yml，填写 xyqg.middleware-host 和数据库密码。地址也支持 XYQG_MIDDLEWARE_HOST，密码支持 XYQG_MYSQL_PASSWORD；两种方式任选。完整字段见[配置说明](docs/getting-started.md#本地配置)。

application.yml 被 Git 忽略，个人维护账号、密码和连接信息放在该文件；公共 application-core.yml 保存行为参数。新环境维护名单默认为空，普通用户的查询与抢券不受影响。

```bash
mvn -B clean package
java -jar xyqg-core-service/target/xyqg-core-service-0.0.1-SNAPSHOT.jar
```

也可用 IDEA 加载根 Maven 项目，以 JDK 17 选择共享的 `XYQG` 启动配置，主类为 `org.javaup.XyqgApplication`。该配置已启用 `JAR manifest` 缩短命令行；手动新建启动项时也选择此方式，详见[启动配置说明](docs/project-renaming.md)。

另开终端启动前端：

```bash
cd xyqg-vue3
pnpm install --frozen-lockfile
pnpm dev
```

访问 http://localhost:5173，后端默认 http://localhost:8085。活动示例为 /voucherDetail/900001；每次首次导入 SQL 时按导入时间生成演示活动的有效期。

## 项目结构

```text
xyqg-core-service/            启动入口、业务接口与 MyBatis-Plus Mapper
xyqg-common/                  公共模型、异常、时间与 ID 编解码
xyqg-id-generator-framework/  发号与节点租约
xyqg-sharding/                月表路由和用户索引分片
xyqg-redis-tool-framework/    Redis 访问、限流与一次性凭证
xyqg-redisson-framework/      分布式锁与布隆过滤器
xyqg-vue3/                    Vue 前端与发布图片
deploy/                       RocketMQ、HotKey 与监控部署
scripts/                      Lua、前端和隔离集成验证
sql/core/                     首次安装与增量 SQL
sql/verify/                   只读核验 SQL
docs/                         链路、部署、边界和验证记录
```

后端共 14 个 Maven 模块（含聚合模块），职责见[项目结构](docs/project-structure.md)。

## 验证

```bash
mvn -B clean package
python scripts/test-core-lua.py --redis-server /path/to/redis-server
python scripts/test-activity-cache-lua.py --redis-server /path/to/redis-server
node --test scripts/test-core-ui.mjs scripts/test-waitlist-ui.mjs scripts/test-reminder-ui.mjs scripts/test-recovery-ui.mjs scripts/test-support-ui.mjs xyqg-vue3/tests/orderPager.test.mjs
python scripts/test-waitlist-integration.py --redis-server /path/to/redis-server
python scripts/test-reminder-integration.py --redis-server /path/to/redis-server
cd xyqg-vue3
pnpm build
```

Java 测试使用隔离数据库和事务实现；Lua 测试使用独立端口 Redis。真实 MySQL/Broker 演练使用随机专用资源，运行要求见[验收说明](docs/final-acceptance.md)。告警的语法及行为测试见[监控说明](docs/recovery-monitoring.md#告警规则验证)。

## 链路说明

- [秒杀](docs/core-seckill.md)、[活动缓存](docs/activity-cache.md)、[发号租约](docs/snowflake-node-lease.md)
- [订单分表](docs/order-monthly.md)、[MyBatis-Plus](docs/mybatis-plus-data-access.md)、[对账补偿](docs/reconciliation.md)
- [FIFO 候补](docs/waitlist.md)、[开售提醒](docs/reminders.md)、[消息观测与恢复](docs/recovery-monitoring.md)
- [登录与媒体](docs/user-and-media.md)、[性能取样与故障验收](docs/final-acceptance.md)、[实际验收记录](docs/final-acceptance-results.md)
- [实现范围](docs/project-scope.md)、[清理检查](docs/cleanup-review.md)、[发布前核对](docs/publication.md)、[干净目录验证结果](docs/publication-verification.md)

验证码登录会返回演示验证码，会员等级切换用于开发验证；尚未接入短信供应商、支付、核销与退款服务。
