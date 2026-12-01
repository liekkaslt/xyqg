# MyBatis-Plus 数据访问统一

项目位于 `E:\computerlearn\code\xyqg`。本轮将新增核心链路中的 JdbcTemplate SQL 全部迁入 MyBatis-Plus，原有商铺、用户等 Mapper 继续复用。

## 数据访问分层

- `CoreOrderProcessMapper` 使用 `BaseMapper<OrderProcess>` 和 Wrapper 查询处理记录、更新终态；幂等插入和 `FOR UPDATE` 保留在 XML 中。
- `CoreOrderMapper` 使用 `BaseMapper<CoreVoucherOrder>` 插入和查询逻辑订单表。ID 使用 `IdType.INPUT`，保留预扣时生成的原订单号和 traceId。
- `CoreStockMapper` 使用 Wrapper 执行带 `stock > 0` 条件的原子扣减、初始化标记更新；库存行锁和恢复扫描通过 XML 实现。
- `CoreUserOrderIndexMapper` 使用显式 SQL 处理 `(user_id, order_id)` 复合主键、游标分页和归属查询。没有将复合主键伪装成单列 `@TableId`。
- `CoreActivityMapper` 管理活动关联查询、库存读、发布/编辑和持久化缓存任务。保留每条语句的 2 秒超时和活动版本锁。
- `MyOrderQueryService` 先通过索引 Mapper 取本页 ID，再用 `LambdaQueryWrapper.in(...)` 查询月表订单，批量查优惠券并恢复索引顺序。

生产 SQL 统一由 MyBatis-Plus 工厂管理。普通 CRUD 采用 BaseMapper/Wrapper，复杂 SQL 通过 Mapper 扩展 XML；两种形式使用同一事务和路由基础设施。应用生产代码已移除 JdbcTemplate 和手动 JDBC SQL。

## 建表、迁移与事务

`CorePhysicalDatabase` 内部持有独立 MyBatis-Plus 工厂和 `CoreSchemaMapper`，在逻辑分表数据源创建前完成物理库校验、月表准备、旧单迁移和检查点更新。这个工厂不作为主 SqlSessionFactory Bean 注册，避免让业务自动配置失效或形成循环依赖。

MySQL 命名锁的获取与释放通过同一个持久 SqlSession 执行，保证绑定同一连接。迁移批次通过 SpringManagedTransactionFactory 参与物理库事务，订单、索引、检查点仍一起提交或回滚。业务 Mapper 使用逻辑分表数据源，库存、订单、索引及处理状态仍在同一本地事务中完成。

动态物理表名封装为 `SqlTableName`，仅允许原订单表、归档、模板、合法月份月表和两个固定索引分片。其余参数使用 `#{}` 绑定。保留丢失历史表/持久索引时停止自动迁移的保护。

## 约定与使用

根目录 `AGENTS.md` 记录了后续新增 SQL 的统一规范。测试夹具与独立验收继续使用 JDBC 直接核验物理数据；被测业务及迁移路径全部执行真实 MyBatis-Plus Mapper。

此次修改不要求重新导入 SQL、不新增中间件、不改变前端接口。代码更新后在 IDEA 重新加载 Maven，停止并重新运行 `XyqgApplication`，让新的 Mapper 和构造依赖生效。

## 验证记录

第一轮 80 项后端测试通过，包括并发重复消费、取消竞争、索引失败回滚、月表范围/IN 路由、活动版本任务、迁移整批回滚和受控表名校验。真实环境验收结果完成后追加。

## 无建表迁移的验收模式

`--orders.monthly.schema-mode=validate` 只校验已有迁移检查点、物理表、引擎和预建月份；启动及定时月表维护均不会执行建表、改名或迁移 SQL。未迁移、缺表或检查点异常时直接拒绝启动。默认 `prepare` 保留原有自动准备行为。只校验模式不会预建未来月份，需要由受控升级提前准备。

新增测试通过会拒绝任何非 SELECT 语句的连接验证上述启动和维护路径。真实库验收使用 validate 模式，避免 ORM 改造时执行结构迁移。


## 最终验收结果

- 最终 83 项后端测试通过（核心模块 80 项、令牌模块 3 项），21 个 Maven 模块打包通过。记录：`.work/mybatis-plus-final-build.log`。
- 最终可执行 JAR 用 `--orders.monthly.schema-mode=validate` 在临时 8086 端口启动成功，验证了主 MyBatis-Plus 工厂与独立物理库工厂的实际装配。
- 真实接口通过：活动详情/版本、两张券的库存、已有订单列表和详情、时间筛选与空区间、跨用户拒绝、未登录 401、原抢券结果查询。
- 使用只读 MySQL 连接执行真实 MP Mapper，检查三笔已有订单、两个用户索引分片及 Snowflake 发号时间映射；另验证获取和释放命名锁使用同一 SqlSession，结束后锁正确释放。未执行业务写入。
- 改造前后完整快照逐项相同：三笔订单和索引、处理记录、月表目录及检查点都保持原值；券 900001 库存 98，券 2124918036988190721 库存 16。没有额外领取优惠券。
- 原默认启动验收曾因自动迁移的潜在数据风险被自动审批拒绝，未执行；补充无 DDL 的 validate 模式和 SELECT-only 连接测试后，使用更安全方式完成验收。
- 本轮自行启动的临时进程已关闭，未操作用户 IDEA。重新构建并重启 `XyqgApplication` 后，用户现有启动配置会加载新的 Mapper。原前端接口兼容，无需新增前端页面或中间件。

真实核验记录：`.work/mybatis-api-verified.json`、`.work/mybatis-real-read-verified.txt`、`.work/mybatis-data-comparison.txt`。改造前后快照：`.work/mybatis-data-before.txt`、`.work/mybatis-data-after.txt`。源文件备份：`.work/mybatis-plus-backup`。
