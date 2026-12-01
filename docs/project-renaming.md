# 工程改名与存量环境

当前工程名为 `xyqg`，所有 Maven 模块使用 `xyqg-` 前缀，前端目录为 `xyqg-vue3`。启动入口为 `org.javaup.XyqgApplication`，后端产物为 `xyqg-core-service/target/xyqg-core-service-0.0.1-SNAPSHOT.jar`。

用 IDEA 打开根 `pom.xml` 后重新加载 Maven，项目 SDK 选择 JDK 17。仓库提供 `.run/XyqgApplication.run.xml`，导入后在顶部运行下拉框选择 `XYQG` 启动配置；其工作目录为根 `pom.xml` 所在目录。前端在 `xyqg-vue3` 下执行 `pnpm dev`。页面仍为 `http://localhost:5173`，后端仍为 `http://localhost:8085`。浏览器用户存储键已改名，首次访问需重新登录。

共享启动配置启用 `SHORTEN_COMMAND_LINE=MANIFEST`，对应 IDEA 中的 `JAR manifest`。IDEA 用临时 classpath JAR 传递依赖，避免 Windows `CreateProcess error=206`，同时避开本机 Java 17 读取参数文件时的中文路径编码问题。已经用 IDEA 实际导入的依赖复现参数文件中的 `SpringApplication` 类加载失败，并验证 manifest 能加载 Spring Boot、MyBatis-Plus、RocketMQ、ShardingSphere 及应用配置资源。

如果点击启动类绿色三角另建了 `XyqgApplication` 本地配置，应在顶部下拉框切换到共享的 `XYQG`，或在该本地配置的“修改选项 → 缩短命令行”中选择 `JAR manifest`。IDEA 自动生成的本地启动项与共享启动项分别保存，修改共享文件不会自动更新本地启动项。

新环境使用 `application.example.yml`，默认数据库为 `xyqg_core`，Redis、MQ 与 HotKey 使用 `xyqg-core` 系列名称。环境变量统一使用 `XYQG_` 前缀；旧的环境变量名不再作为公开配置入口。

## 已有环境的资源别名

工程改名不迁移数据库或重建消息资源。已有环境在被 Git 忽略的 `application.yml` 保留原数据库连接、`orders.monthly.schema` 和以下 `xyqg.runtime` 值，公共 `application-core.yml` 引用这些值。缺省值全部使用新工程名。

| 本地别名 | 对应资源 |
|---|---|
| `redis-key-prefix` | 通用 Redis 键及一次性凭证前缀 |
| `seckill-prefix` | 抢券预扣、去重、待恢复、候补和通知状态 |
| `orders-topic` / `orders-group` | 正常下单 Topic 和消费组 |
| `replay-topic` / `replay-group` / `dlq-reader-group` | 重放和死信归档资源 |
| `reminder-topic` / `reminder-group` | 定时提醒消息资源 |
| `activity-cache-prefix` | 活动缓存、版本及失效通知 |
| `hotkey-app-name` | Worker 已有的应用注册及 etcd 规则 |
| `snowflake-prefix` | 节点独占租约和时间高水位 |

例如，已有资源使用 `legacy-core`，可以在本地配置中设置：

```yaml
xyqg:
  runtime:
    seckill-prefix: legacy-core
    orders-topic: legacy-core-orders
    orders-group: legacy-core-order-consumer
    snowflake-prefix: legacy-core:snowflake
```

按表核对全部已有资源；示例不是完整迁移配置。改变 Snowflake 前缀会脱离原节点租约和时间高水位，改变 MQ 消费组会改变消费进度，不能将这些值当作页面标题随意替换。

监控使用新的 `xyqg-core` / `xyqg-rocketmq` 作业名和 `xyqg.monitoring.token` 配置键。已有 Token 保留，消费组筛选通过被 Git 忽略的 `.work/monitoring/consumer-group-pattern.txt` 保存。也可执行 `deploy/monitoring/start-windows.ps1 -ConsumerGroupPattern 'legacy-core-.*'`；后续启动自动读取保存的值。

已有虚拟机容器、卷、Worker 服务和目录继续使用原名称及自动启动配置。不要为了工程改名重跑首次导入 SQL 或新环境安装脚本；公开部署脚本默认创建新名称的资源，供新环境使用。

## 开源来源

`NOTICE.md` 和 README 的来源段落保留上游原项目名及真实 URL，第三方包、许可证和作者署名保留原样。

## 改名验证（2026-12-01）

14 个 Maven 模块打包、249 项 Java 测试、84 项前端测试和 Vue 生产构建通过；8 条告警规则、4 组告警行为用例及 9 项监控配置检查通过。改名前后以各自版本的类加载并比较本地配置，26 项数据连接、资源身份和维护设置一致，比较过程没有输出密码。

使用公开配置模板和独立数据库、Redis 命名空间及 MQ Topic/消费组，构建出的 JAR 在独立端口完成启动与 13 项接口、权限、指标、静态页面检查，三个消费组确认连接。测试库存保持 100、订单为 0，临时资源已核验清理；没有领取原活动的券。
