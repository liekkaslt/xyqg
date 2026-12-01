# 项目结构与中间件职责

根 Maven 工程包含 14 个模块，其中 4 个是聚合模块。默认运行核心交易模式，旧交易模式已移除。

```text
项目根目录/
├─ xyqg-core-service/          后端启动入口、业务接口及 MyBatis-Plus Mapper
├─ xyqg-common/                公共异常、基础常量、时间及 Snowflake 编解码
├─ xyqg-id-generator-framework/ 发号器和 Redis 独占节点租约
├─ xyqg-sharding/              月表路由和用户索引分片
├─ xyqg-redis-tool-framework/   Redis 缓存、三维限流和一次性令牌
├─ xyqg-redisson-framework/     Redisson 公共配置、分布式锁和布隆过滤器
├─ xyqg-vue3/                  Vue 前端；public/imgs 为随项目发布的图片
├─ deploy/                     RocketMQ、HotKey 和 Prometheus 部署工具
├─ scripts/                    Lua、前端、真实中间件及性能取样工具
├─ sql/core/                   新安装和增量 SQL
├─ sql/verify/                 只读数据库核验 SQL
├─ docs/                       功能、部署、边界及验收说明
├─ pom.xml                     后端构建和依赖版本
├─ README.md                   启动、验证和文档入口
└─ LICENSE                     原项目开源许可证
```

## 核心服务按功能组织

| 包 | 职责 |
|---|---|
| activity | 活动详情、多级缓存、失效任务和热点客户端 |
| seckill | 预扣、异步成单事务、结算和恢复补投 |
| orders | 月表维护、迁移、用户订单查询及路由检查 |
| reconciliation | 双向核对、持久扫描进度和补偿任务 |
| waitlist | FIFO 候补报名、分配、退出与资格复核 |
| reminder | 订阅、版本化开售任务、消息中心和 SSE |
| recovery | 失败归档、死信拉取、重放任务和维护接口 |
| observability | 消费回调和事务阶段指标 |
| security、upload | 商铺维护权限和用户图片存储 |
| controller、service、entity | 保留的商铺、登录、会员和笔记业务 |
| database、mapper | 受控物理库访问、Mapper 和启动迁移 |

普通 CRUD 使用 MyBatis-Plus BaseMapper/Wrapper；锁、条件表达式和迁移使用同一 MyBatis-Plus 工厂管理的 Mapper XML。物理表名必须通过 SqlTableName 校验。

## 实际需要的中间件

| 组件 | 职责 | 运行位置 |
|---|---|---|
| MySQL | 订单、库存、索引、处理流水、持久任务与消息中心 | CentOS |
| Redis | 预扣、候补、限流、缓存、租约和失效/通知广播 | CentOS |
| RocketMQ NameServer、Broker/Proxy | 普通订单、重放订单与定时提醒 | CentOS 两个容器 |
| HotKey Worker、etcd | 热点识别推送、规则和 Worker 注册 | CentOS |
| Prometheus | 采集应用与 Broker 指标、计算规则 | Windows，可按需运行 |

当前链路不需要 Kafka、RabbitMQ、Nacos 或外部 ZooKeeper 服务。ShardingSphere 的 H2 元数据依赖、SnakeYAML 兼容类以及 HotKey Worker 覆盖源码仍有运行用途，保留相应依赖和许可证。

ShardingSphere 传递引入的 Quartz 库予以保留；业务任务使用 Spring Scheduled，已关闭无业务引用的 Spring Boot Quartz 自动调度器。

## 本地生成文件

.idea、target、node_modules、dist、logs、.work、.local 以及本地 application.yml 不进入版本控制。.work 中的监控程序、构建缓存和部署产物属于本地工具；上传图片默认位于进程工作目录的 .local/uploads，可通过 XYQG_UPLOAD_DIRECTORY 指定。

首次克隆按 README 和 docs/getting-started.md 从 application.example.yml 创建本地配置；维护名单、地址和订单物理库配置保存在本地文件。已有数据库继续使用原有数据与迁移检查点，不重新导入初始化 SQL。已有月表归档属于业务迁移凭据。
