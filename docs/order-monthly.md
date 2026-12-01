# 订单按月分表与我的订单

代码目录：`E:\computerlearn\code\xyqg`。IDEA 继续启动 `XyqgApplication`，默认启用 `core`。中间件和数据库地址仍从 `application.yml` 读取，本轮没有增加虚拟机服务。

## 写入与路由

`tb_voucher_order` 是逻辑表，物理表为 `tb_voucher_order_yyyyMM`。ShardingSphere 5.3.2 使用自定义精确和范围分片算法，从原 Snowflake 订单号解出发号时间，按 `Asia/Shanghai` 月份路由。共享的 `OrderIdTime` 与原发号器使用同一纪元 `1288834974657` 和 22 位时间偏移，没有改变已有 ID 的解释。

发号节点现改为[固定配置和独占租约](snowflake-node-lease.md)，不再自动计数回绕或使用 MAC/PID 降级编号。租约异常会停止生成新 ID，已有订单及其路由不受编号分配方式变化影响。

跨月投递、消费重试和补投继续使用原订单号。订单 `create_time` 也使用该 ID 的发号时间，不使用消费时间或另一次系统时间读数。`[开始时间, 结束时间)` 转换为 ID 下界后查询；恰好在下月零点的排他上界不会多查下月表。未注册的目标月表拒绝写入，不会落入当前月或默认表。

用户索引逻辑表 `tb_user_order_index` 按 `user_id % 2` 分成 `_0`、`_1`，主键为 `(user_id, order_id)`，并有 `(voucher_id, order_id)` 索引。没有增加 `(user_id, voucher_id)` 唯一约束或领券资格表。

成单在同一个物理 MySQL 库、同一个本地事务中完成：锁定 `tb_order_process` → 条件扣减库存 → 插入月表订单 → 插入用户索引 → 提交 CREATED 状态。任何一步失败都整体回滚；重复消费先读取处理记录终态。Redis 确认/释放仍在数据库提交后处理，恢复扫描、取消与旧请求结果接口继续依赖全局处理表，不扫描所有月表。初始库存保护改从两张用户索引检查已有订单。

## 首次启动和已有数据

本轮自动迁移只对配置的 `orders.monthly.schema`（默认 `xyqg_core`）执行。先校验物理 MySQL 库、原核心字段、活动缓存增量表和关键表 InnoDB 引擎，再获取 MySQL 命名锁进行建表与迁移。

1. 将旧物理 `tb_voucher_order` 原子改名为 `tb_voucher_order_legacy`，作为只读归档保留。旧版程序之后无法继续向旧表写入；上线前须停止旧后端。
2. 创建月表目录、迁移检查点和两张用户索引；旧订单按原 ID 月份以每批 200 行迁入。订单及索引与该批检查点一起提交。所有原字段保留，只有新月表 `create_time` 统一为 ID 发号时间；归档原值不变。
3. 重复启动读取检查点，不重复迁入；目标已有记录与原值冲突会中止，保留归档供检查。迁移未完成时不会发布业务数据源。
4. 预建上月、当月和下月（配置可增加未来月份），保留已登记的历史月表。每分钟检查目录，新增月份后在线更新本实例路由。多实例通过同一命名锁协调 DDL，各实例刷新自己的规则。

丢失已登记月表、持久索引、迁移目录或检查点时拒绝用空表顶替。启动日志会输出 `ORDER_MONTH_READY`，维护失败输出 `ORDER_MONTH_MAINTENANCE_FAILED`。先查日志和备份，不能重跑示例初始化 SQL 来修复。

已有数据库无需手动导入新初始化 SQL，也不用重新领取优惠券。**不要再次执行 `01_schema_and_demo.sql`**；它会重新创建旧逻辑名称的物理表，与归档同时存在时新版会拒绝启动。Maven 重新加载后运行新版程序即可自动升级。升级前文件备份在 `.work/monthly-orders-backup`；实际库的升级前快照在 `.work/monthly-orders-before.txt`。

若尚未接收新订单，回退可在停止新版之后、核对原归档与检查点的情况下恢复旧表名。接收新订单后不能只改名或删月表回滚，须先把新增订单和用户索引完整迁回并核对库存。本项目没有自动执行反向迁移。

## 查询接口与页面

接口均要求登录，从登录态取用户 ID，忽略客户端提供的其他用户 ID。

- `GET /orders?limit=10&before=<订单号>&from=2026-11-01T00:00:00&to=2026-12-01T00:00:00`：时间可同时省略；北京时间，左闭右开，`limit` 为 1～50。返回 `items`、`nextCursor`、`hasMore`。
- `GET /orders/{orderId}`：先查当前用户索引，再按原 ID 定位月表；不存在与他人订单统一返回未找到。

列表先在单个用户索引分片按订单号倒序读取 `limit + 1` 个 ID，使用排他游标翻页，不使用 OFFSET。随后用本页 ID 的 IN 查询访问相关月表，批量查券展示信息，再按索引顺序组装。不会为每行单独查询优惠券，也不需要查询全量订单总数。新订单只出现在刷新后的首页，不会挤动已获取游标后的页面。

前端新增 `/orders` 列表与 `/orders/:id` 详情，个人中心有“我的订单”，抢券成功后可直接“查看订单”。列表支持时间筛选、刷新、加载更多、错误重试，筛选变化/退出页面会取消旧请求并忽略晚到结果。所有订单号保持字符串，避免 JavaScript 大整数精度丢失。

本页列出已成单记录。处理中和取消的抢券尝试仍在原“查看结果”流程；未扩展支付、退款或核销业务。券名和价格展示当前优惠券数据，并明确提示；没有把它伪装成历史实付快照。

## 验证

```powershell
mvn -pl xyqg-core-service -am "-Dtest=Core*,Activity*,Order*,Monthly*,MyOrder*,Seckill*" "-Dsurefire.failIfNoSpecifiedTests=false" package
node --test xyqg-vue3/tests/orderPager.test.mjs
node scripts/test-core-ui.mjs
pnpm --dir xyqg-vue3 build
```

新增测试使用隔离 H2 与真实 ShardingSphere 路由，覆盖月份/时区边界、范围排他上界、跨月重试、迁移检查点冲突及恢复、缺表拒绝重建、索引失败整体回滚、索引分页顺序与权限、在线增加月份。分页查询测试临时移除无关月表，确认本页查询不会访问它。前端测试覆盖长游标、筛选竞态、重复加载、重试和退出页面。

订单与索引的完整双向对账已接入，详见[对账说明](reconciliation.md)。当前仍采用同库事务；跨订单数据库购券资格与持久化接收日志的范围见[实现边界](project-scope.md)。月表功能测试不代表生产最大 TPS。


## 本轮完成与真实环境核验（2026-11-24）

- 77 项后端测试通过（核心模块 74 项、令牌模块 3 项）；最终查询时区调整后另重跑 22 项分表专项测试通过。21 个 Maven 模块打包成功，最终可执行 JAR 启动通过。
- ShardingSphere 内部元数据需要嵌入式 H2，已从测试依赖调整为分表模块的运行依赖。业务数据继续存于原 MySQL；不需要在虚拟机安装 H2 或新服务。排除了本环境不用、且会因缺 PostgreSQL 驱动遮盖 SQL 错误的异常转换插件。
- 首次升级已实际迁移完成：`tb_voucher_order_legacy` 保留 2 笔订单，`tb_voucher_order_202611` 与用户索引保留相同 2 笔订单，检查点为 `DONE`。目录包含 202610、202611、202612。
- 在真实 MySQL 中对临时测试订单执行整体回滚，验证库存、订单月表、用户索引、处理记录全部回滚。没有增加持久订单，没有额外领取原测试券。
- 真实接口核验了已有订单列表/详情、时间筛选、空区间、未知订单与跨用户拒绝、未登录 401，以及原抢券结果接口。最终原券 900001 库存仍为 98，两笔处理记录仍为 CREATED 且 redis_synced=1。
- 应用启动时固定默认时区为 `Asia/Shanghai`，保留旧 JDBC/LocalDateTime 转换的北京时间语义；订单查询也显式使用该时区。以 `-Duser.timezone=UTC` 启动最终 JAR，仍验证出原订单时间 2026-11-23 22:23:54、活动结束时间 2026-11-24 21:11:17。
- 店铺页、活动详情、订单详情共用按分转元的金额格式化。原示例数据 pay_value=500 表示 5.00 元；此前旧页面显示 500.00 元的问题已修复。店铺页和活动页的成功结果均补了“查看订单”入口。
- 16 项前端行为测试及生产构建通过。浏览器已实际验证个人中心入口、列表、详情和日期筛选。最后补齐的店铺订单按钮及金额统一通过组件编译，但最终一轮可视化复查因浏览器工具连续重连超时未能完成，不能将它记为已通过。

验收后已关闭自行启动的 8086 后端、5174 前端；没有操作用户 IDEA，也没有修改已有前端开发服务的代理。后续在 IDEA 重新加载 Maven，启动 `XyqgApplication`；从个人中心进入“我的订单”。已有数据库无需重跑 SQL，虚拟机无需重新部署 Worker 或 RocketMQ。

核验记录保存在 `.work/monthly-final-db-verified.txt`、`.work/monthly-mysql-verified.txt`、`.work/monthly-api-verified.json`、`.work/monthly-final-runtime-verified.json`；最终打包日志为 `.work/monthly-orders-wall-time-package.log`，前端构建日志为 `.work/monthly-orders-frontend-final.log`。

## 数据访问方式更新

核心数据访问现已统一为 MyBatis-Plus，普通 CRUD 使用 BaseMapper/Wrapper，复杂查询和迁移使用 Mapper XML；实现和验收记录见 [MyBatis-Plus 数据访问说明](mybatis-plus-data-access.md)。原事务、路由及缓存保护行为保留。
