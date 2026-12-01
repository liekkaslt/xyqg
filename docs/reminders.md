# 开售提醒、可靠任务与消息中心

## 用户行为

- 登录用户在商铺券列表、活动详情中订阅或取消开售提醒。以数据库时间判断是否截止，开售后不能修改本轮订阅。
- 同一用户、活动、开售版本只生成一条站内消息。提醒不会代替用户抢券，也不保证领取成功。
- 在线用户收到 SSE 变化提示后，前端通过鉴权接口读取消息并弹出提示。离线用户再次登录后可在“我的消息”查看持久记录和未读数量。
- 首次登录读取当前消息游标，旧消息保留在消息中心，不批量重放历史弹窗。在线断线重连、切回页面和每 60 秒补查新消息。
- “活动维护”沿用 `activity.cache.manager-user-ids` 白名单；未加入名单的普通用户不能发布和改期。本地维护账号按用户授权配置。管理员只能修改尚未开售且没有领取/候补历史的活动时间。

消息中心是本轮交付的业务提醒渠道；没有接入短信、邮件或浏览器系统通知。

## 可靠执行链路

```mermaid
flowchart LR
  A[发布活动或改期] --> B[同库事务写开售版本与提醒任务]
  B --> C[同步 Redis 准入计划与缓存]
  C --> D[进入一小时窗口后投递定时消息]
  D --> E[RocketMQ 到期唤醒任务]
  B --> F[数据库扫描到期和租约过期任务]
  E --> G[条件抢占任务租约]
  F --> G
  G --> H[冻结订阅范围并按游标分批]
  H --> I[同库事务写消息和批次进度]
  I --> J[提交后 Redis Pub/Sub]
  J --> K[SSE 提示在线用户]
  I --> L[鉴权消息中心与断线补查]
```

`ReminderTransport` 使用独立的 `xyqg-core-reminders` DELAY Topic，不占用原下单 Topic。消息只携带任务、活动和开售版本，消费端校验归属后将到期任务唤醒，再确认消费；一条消息不承担全量订阅者发送过程。

任务先持久化，再由发送线程领取发送租约。Broker 确认成功后才记录 `SENT`；超时、失败或确认结果不明会按原任务重试。投递可能重复，因此消费和落库均须幂等。提前到达的消息不能越过数据库记录的开售时间；旧版本消息不能唤醒新一轮计划。

超过一小时的计划先留在数据库，进入窗口后再投递。即使消息丢失、发送失败或进程停止，到期扫描仍可领取未完成任务；数据库和应用恢复后继续执行。执行时活动已经结束则终止旧任务，不补发过时的开售通知。

## 分批、并发与事务

`ReminderTransactions` 由独立 Spring Bean 的 `@Transactional` 方法执行。生产 SQL 全部通过 MyBatis-Plus Mapper：普通查询用 `BaseMapper`/Wrapper，行锁、条件更新和批量写入用 XML。

1. 订阅事务对活动计划加共享锁；获得锁后重新读取数据库时间。第一批执行对同一计划加排他锁，等待此前已接受的订阅事务结束，再冻结订阅 ID 上界。批处理事务单独使用 `READ_COMMITTED`，避免最初的任务查询在 MySQL 默认可重复读下固定旧快照，遗漏刚提交的订阅或读到已经取消的订阅；其他事务保持原隔离级别。后续新订阅不能越过开售截止线。
2. 每次最多读取 200 个有效订阅。实例通过条件更新获得 30 秒租约和随机 token，其他实例只在租约到期后接管。
3. 本批通知、用户消息序列、批次游标在同一 MySQL 事务提交。提交前再次核对租约归属和有效期，失败则整批回滚。宕机后从已提交游标继续。
4. `(voucher_id,user_id,sale_version)` 唯一约束防止重复通知。每个用户独立的消息序列在行锁下递增，避免不同活动并发提交时，前端把较晚提交的小全局 ID 永久跳过。
5. SSE 和 Redis 发布发生在提交后。推送失败不改变已经提交的通知，鉴权补查接口可取回记录。

发送线程、批处理线程、Redis 发布队列、SSE 写线程和连接数量均有上界。队列满时保留数据库任务或合并变化提示，等待后续扫描；不将订阅用户数量等比例转换成无界线程或内存队列。

SSE 慢写检测只发起任务取消和异步关闭。可能等待 Spring emitter 发送锁的 `complete()` 在独立的两线程、有界关闭队列中执行，不占用共享调度线程或停止线程。被取消的任务可能仍在底层 I/O 中，连接名额要等写出真正退出并完成关闭后才释放；关闭排队失败会保留记录并由检测任务重试。10 秒是慢写识别阈值，不是底层网络 I/O 必然退出的硬期限。

消息中心的“查看活动”同时检查登录会话、页面代次和最后一次打开操作；页面卸载、账号切换或更新的点击会使旧响应失效，迟到的成功和失败响应不会再跳页或弹旧错误。

## 改期与秒杀准入

改期事务锁定当前计划，并校验客户端 `expectedVersion`。先用 Redis Lua 关闭同一活动的准入门，再同时更新 `sale_version`、`detail_version`、开售时间、新提醒任务、旧任务状态与缓存失效任务。

Redis 门控是与预扣键同槽的第九个键：`xyqg-core:seckill:{voucherId}:sale:plan`。它保存 `ACTIVE` / `CHANGING`、开售版本和时间；新预扣、候补报名、候补分配都读取该计划，避免旧详情缓存提前放行。已有原流水的查询和安全释放仍可继续。

如果数据库事务回滚或进程中断，门控保持关闭。后台读取已提交数据库计划，在共享行锁下清缓存并用快照 CAS 重新激活。没有 TTL 自动放行，也不会让迟到的旧同步覆盖更新版本。活动存在领取或候补历史时拒绝改期，避免已有资格和新时间冲突。

## 存储与升级

启动使用现有私有 `CorePhysicalDatabase` MyBatis-Plus 工厂和数据库命名锁完成迁移，无需重导初始化 SQL：

| 对象 | 用途 |
|---|---|
| `tb_seckill_voucher.sale_version` | 开售计划版本，与详情缓存版本分开 |
| `tb_activity_subscription` | 用户订阅状态 |
| `tb_activity_reminder_task` | 发送状态、执行租约、冻结范围和批次游标 |
| `tb_activity_notice` | 站内消息、未读状态和幂等唯一键 |
| `tb_notice_user_cursor` | 每个用户按提交顺序增长的消息序列 |
| `tb_core_schema_revision` | 迁移 PREPARING/READY 标记 |

迁移中断后可在 PREPARING 状态幂等继续；已经 READY 后发现消息或任务历史表缺失会拒绝启动，避免把历史丢失当成首次安装。`orders.monthly.schema-mode=validate` 只校验，需要先在受控升级过程中完成 prepare 迁移。

已有 RocketMQ 环境只执行一次以下脚本，不需要重建容器：

```powershell
Set-Location -LiteralPath 'E:\computerlearn\code\xyqg'
scp .\deploy\rocketmq\enable-reminders.sh root@192.168.182.101:/root/xyqg-core-rocketmq/
```

```bash
bash /root/xyqg-core-rocketmq/enable-reminders.sh 192.168.182.101
```

脚本幂等创建 DELAY Topic 和独立提醒消费组，不修改原下单 Topic，不重启容器。后端仍由 IDEA 使用 JDK 17 启动；新增表随首次新版启动建立。原订单号、库存和订阅以外的业务数据无需重置。

## 配置与接口

配置在 `application-core.yml` 的 `seckill.reminder`：默认批次 200、租约 30 秒、投递窗口 3600 秒、单实例 SSE 上限 256、同用户上限 3。`enabled=false` 暂停新增订阅，已承诺的任务仍会恢复执行。

| 接口 | 用途 |
|---|---|
| `GET/POST/DELETE /reminders/{voucherId}` | 查看、订阅、取消当前用户的提醒 |
| `GET /notices/summary` | 未读数量和该用户最新消息序列 |
| `GET /notices?before=&limit=` | 消息中心按消息 ID 向前翻页 |
| `GET /notices?after=&limit=` | 按用户消息序列补查新消息 |
| `POST /notices/{id}/read` | 当前用户标记已读 |
| `GET /notices/stream` | SSE 变化提示 |
| `GET /activity-admin/permissions` | 查看维护权限 |
| `GET/PUT /activity-admin/{voucherId}/sale-plan` | 维护账号查看或修改开售计划 |

接口从登录会话取得用户身份，忽略客户端伪造的用户 ID。前端使用带 `Authorization` 的 fetch 流式读取 SSE，不把 token 放到 URL。连接每 15 秒心跳、5 分钟主动重连；会话校验缓存最长 10 秒，登录失效后关闭连接。SSE 只传变化提示，不携带私有消息正文。

Redis Pub/Sub 与 SSE 都是尽力及时送达；补查和持久化消息负责可恢复性。后端停止、中间件故障或浏览器休眠会造成延迟，这套链路不承诺毫秒级提醒。

## 验证

```bash
mvn clean package
python scripts/test-core-lua.py --redis-server /path/to/redis-server
node scripts/test-core-ui.mjs
node scripts/test-waitlist-ui.mjs
node scripts/test-reminder-ui.mjs
python scripts/test-waitlist-integration.py --redis-server /path/to/redis-server
python scripts/test-reminder-integration.py --redis-server /path/to/redis-server
```

MySQL 的可重复读行为需要另跑真实数据库回归。先设置 JDK 17 和密码环境变量，再执行（账号需要创建和删除测试库的权限）：

```powershell
$env:XYQG_MYSQL_CHECK_PASSWORD = '你的测试库管理账号密码'
python scripts/test-reminder-mysql.py --host 192.168.182.101 --port 3306 --username root
Remove-Item Env:\XYQG_MYSQL_CHECK_PASSWORD
```

工具使用当前月表路由规则，只创建并删除 `xyqg_test_reminder_` 加随机 UUID 的独立数据库，不连接 `xyqg_core` 布置数据。七个场景覆盖开售边界的新订阅、取消和重新订阅，以及游标回滚、租约接管、批次幂等和同一用户的消息提交顺序。

Java 测试覆盖真实 Spring 事务与 MyBatis-Plus、重复唤醒、旧版本丢弃、租约失效回滚、订阅冻结竞争、跨活动消息提交顺序、SSE 鉴权和线程身份清理。组合测试启动专用 Redis、H2 和两个独立 SSE Hub，验证事务回滚后的门控恢复、跨实例 Pub/Sub 提示、持久化已读和库存不变；不会写虚拟机数据库，也不等同于真实 Broker 定时投递或容量压测。

### 2026-11-26 真实环境验收

- 在 CentOS RocketMQ 5.3.2 上创建独立 DELAY Topic 和提醒消费组，Windows SDK 路由读取通过。
- IDEA 新版启动完成 MySQL 增量迁移，四张提醒数据表及迁移标记表均为 InnoDB，迁移状态 READY。
- 使用独立验证账号和没有商铺入口的临时活动，在真实 Broker、Redis、MySQL 和 HTTP SSE 上完成到期提醒：一次确认投递、消费唤醒、任务 DONE、唯一通知落库、在线变化提示和已读持久化。重复订阅没有产生重复通知，全程未领券。
- 验证账号、活动、任务、通知、会话及对应 Redis 缓存已清理，并独立查询确认无残留。
- 匿名和 URL token 请求被拒绝，伪造用户 ID 无效，普通账号不能维护活动。原订单仍可查询，Redis 开售计划为 ACTIVE，测试券库存仍为 98。
- 验收结束后，原订单、处理流水、库存、用户索引、迁移进度和物理月表的只读快照与升级前逐字节一致。

本次包含真实单活动定时投递演练；并发故障场景由隔离测试覆盖，尚未进行容量压测。

后续复查发现原批处理事务在 MySQL 默认可重复读下存在开售边界漏发，SSE 同步关闭会阻塞调度线程，消息页迟到已读回包会在卸载后跳页。本次修复分别调整批处理隔离级别、隔离并限制关闭操作及保留资源计数、校验页面与操作代次，并增加针对性回归；上述正常演练记录不代替这些并发场景的验证。

修复后验收：180 项 Java 全量测试、16 项提醒前端行为测试、7 个真实 MySQL 与当前月表路由场景、Redis/H2/双实例 SSE 组合测试及前后端构建均通过。IDEA 重启后再次完成真实 RocketMQ 定时投递、消费唤醒、通知落库、HTTP SSE 提示和已读验证；临时测试数据已清理并独立复核。修复前后原业务只读快照逐字节一致，测试券库存仍为 98。
