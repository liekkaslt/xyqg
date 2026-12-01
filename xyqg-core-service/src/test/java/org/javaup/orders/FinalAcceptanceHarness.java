package org.javaup.orders;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.rocketmq.client.apis.*;
import org.apache.rocketmq.client.apis.consumer.*;
import org.apache.rocketmq.client.consumer.DefaultMQPullConsumer;
import org.apache.rocketmq.client.impl.MQClientManager;
import org.apache.rocketmq.common.TopicConfig;
import org.apache.rocketmq.remoting.protocol.subscription.SubscriptionGroupConfig;
import org.javaup.mapper.*;
import org.javaup.observability.ConsumeTransactionMetrics;
import org.javaup.persistence.MyBatisTestSupport;
import org.javaup.reconciliation.ReconcileRecords;
import org.javaup.recovery.*;
import org.javaup.seckill.*;
import org.javaup.service.ISeckillVoucherService;
import org.javaup.waitlist.*;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.*;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import static org.mockito.Mockito.mock;

/** Real core-pipeline benchmark. All writes are confined to a random schema and owned MQ/Redis namespaces. */
@SuppressWarnings("deprecation")
public final class FinalAcceptanceHarness {
    static final Path WORK=Path.of(".work/final-acceptance");
    final String host,port,user,password,runId,tag,schema,url;
    final CoreSeckillProperties core=new CoreSeckillProperties();
    final RecoveryProperties recovery=new RecoveryProperties();
    final SimpleMeterRegistry metrics=new SimpleMeterRegistry();
    final ConcurrentMap<Long,Long> starts=new ConcurrentHashMap<>(),completed=new ConcurrentHashMap<>();
    final Set<Long> failAfterWrite=ConcurrentHashMap.newKeySet();
    final AtomicInteger sequence=new AtomicInteger();
    final List<Map<String,Object>> rounds=new ArrayList<>(),faults=new ArrayList<>();
    Cases cases;LettuceConnectionFactory redisFactory;StringRedisTemplate template;RedisReservations redis;
    DefaultMQPullConsumer admin;PushConsumer consumer,backlogConsumer;RocketOrderMessageSender sender;ReplayTransport replay;RocketDlqReader reader;
    OrderMessageHandler handler;
    Map<String,Object> backlog=Map.of();
    CoreOrderTransactionService transactions;CoreOrderSettlement settlement;FailureRecords records;ReplayRequests requests;ReplayWorker worker;DlqArchiver archiver;
    boolean adminStarted,schemaCreated;long consumeSuccess;

    public static class SwitchablePool extends HikariDataSource {
        volatile boolean unavailable;
        // Generic pool metadata uses the standard URL property for custom pool subclasses.
        public String getUrl(){return getJdbcUrl();}
        @Override public Connection getConnection() throws SQLException {
            if(unavailable)throw new SQLException("isolated acquisition failure","08006");return super.getConnection();
        }
    }
    static class Cases extends ReplayMySqlIntegrationHarness.Cases {
        final SimpleMeterRegistry registry;
        Cases(String url,String user,String password,SimpleMeterRegistry registry){super(url,user,password);this.registry=registry;}
        @Override HikariDataSource physicalSource(){var pool=new SwitchablePool();pool.setJdbcUrl(url);pool.setUsername(user);pool.setPassword(password);pool.setMaximumPoolSize(8);pool.setMinimumIdle(1);pool.setMetricsTrackerFactory(new com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory(registry));return pool;}
    }
    FinalAcceptanceHarness(String host,String port,String user,String runId) {
        if(!host.matches("[a-zA-Z0-9.-]+") || !port.matches("[0-9]{1,5}") || !runId.matches("[a-f0-9]{32}"))throw new IllegalArgumentException("Invalid test connection or run ID");
        this.host=host;this.port=port;this.user=user;this.runId=runId;password=System.getenv("XYQG_MYSQL_CHECK_PASSWORD");
        if(password==null)throw new IllegalArgumentException("Missing test password environment variable");
        tag="it_final_"+runId.substring(0,16);schema="xyqg_test_final_"+runId;
        url="jdbc:mysql://"+host+":"+port+"/"+schema+"?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=5000&socketTimeout=15000";
        core.setEnabled(true);core.setRedisPrefix(tag);core.setEndpoints(host+":8081");core.setTopic(tag+"_orders");core.setConsumerGroup(tag+"_consumer");core.setReservationSeconds(600);core.setSendTimeoutMillis(5000);
        recovery.setNameserver(host+":9876");recovery.setReplayTopic(tag+"_replay");recovery.setReplayConsumerGroup(tag+"_replay_consumer");recovery.setDlqReaderGroup(tag+"_reader");recovery.setSharedQps(20);recovery.setCooldownMillis(1000);
    }
    public static void main(String[] args) throws Exception {
        if(args.length<3 || args.length>4)throw new IllegalArgumentException("host port username [--cleanup]");
        org.springframework.boot.logging.LoggingSystem.get(FinalAcceptanceHarness.class.getClassLoader()).setLogLevel("ROOT",org.springframework.boot.logging.LogLevel.WARN);
        Files.createDirectories(WORK);
        boolean cleanup=args.length==4 && "--cleanup".equals(args[3]);String run;
        if(cleanup){var properties=new Properties();try(var input=Files.newInputStream(WORK.resolve("resources.properties"))){properties.load(input);}run=properties.getProperty("runId","");}
        else run=UUID.randomUUID().toString().replace("-","");
        var test=new FinalAcceptanceHarness(args[0],args[1],args[2],run);
        if(cleanup){test.connectRedis();test.connectAdmin();test.schemaCreated=true;test.cleanup();return;}
        test.resourceState("RUNNING");Throwable failure=null;
        try {
            test.setup();
            test.round("warmup",100,16,16,2,false);
            String raw=System.getenv().getOrDefault("XYQG_BENCH_CONCURRENCY","1,4,8");
            int count=Integer.parseInt(System.getenv().getOrDefault("XYQG_BENCH_REQUESTS","120"));
            if(count<32 || count>2000)throw new IllegalArgumentException("requests must be 32..2000");
            int voucher=101;
            for(String value:raw.split(",")){int concurrency=Integer.parseInt(value);if(concurrency<1 || concurrency>16)throw new IllegalArgumentException("concurrency must be 1..16");test.round("core-c"+concurrency,voucher++,count,count,concurrency,true);}
            test.round("sold-out-contention",200,24,96,8,true);
            test.backlogDrain();test.rollbackAndReplay();test.databaseOutageAndArchive();test.duplicateDelivery();test.cancelBeforeLateMessage();
            test.report("PASSED",null);System.out.println("FINAL_ACCEPTANCE_PASS all-rounds-and-faults");
        }catch(Exception|AssertionError error){failure=error;test.report("FAILED",error.getClass().getSimpleName()+": "+error.getMessage());throw error;}
        finally {try{test.cleanup();}catch(Exception|AssertionError error){if(failure!=null)failure.addSuppressed(error);else throw error;}}
    }
    void connectRedis() {
        var config=new RedisStandaloneConfiguration(host,6379);var secret=System.getenv("XYQG_REDIS_CHECK_PASSWORD");if(secret!=null && !secret.isBlank())config.setPassword(secret);
        redisFactory=new LettuceConnectionFactory(config);redisFactory.afterPropertiesSet();redisFactory.start();template=new StringRedisTemplate(redisFactory);template.afterPropertiesSet();
        redis=new RedisReservations(template,new ObjectMapper(),core);
    }
    void connectAdmin() throws Exception {admin=new DefaultMQPullConsumer(tag+"_admin");admin.setNamesrvAddr(host+":9876");admin.setInstanceName(tag);admin.setMqClientApiTimeout(10000);admin.start();adminStarted=true;}
    void setup() throws Exception {
        connectRedis();connectAdmin();
        try(var connection=adminConnection();var statement=connection.createStatement()){statement.execute("CREATE DATABASE "+schema+" CHARACTER SET utf8mb4");schemaCreated=true;}
        cases=new Cases(url,user,password,metrics);cases.init();cases.reset();
        var sessions=MyBatisTestSupport.sessions(cases.runtime.dataSource());
        var observedOrders=new CoreOrderRepository(sessions.getMapper(CoreOrderProcessMapper.class),sessions.getMapper(CoreStockMapper.class),sessions.getMapper(CoreOrderMapper.class),sessions.getMapper(CoreUserOrderIndexMapper.class)) {
            @Override public void createOrder(OrderProcess process){super.createOrder(process);if(failAfterWrite.remove(process.getOrderId()))throw new IllegalStateException("isolated failure after all order writes");}
        };
        var target=new CoreOrderTransactionService(observedOrders,redis,mock(WaitlistQualification.class));
        var proxy=new AspectJProxyFactory(target);proxy.setProxyTargetClass(true);proxy.addAspect(new ConsumeTransactionMetrics());
        proxy.addAdvice(new TransactionInterceptor(cases.tx.getTransactionManager(),new AnnotationTransactionAttributeSource()));transactions=proxy.getProxy();
        var coordinator=new CoreWaitlistCoordinator(redis,mock(RedisWaitlistStore.class),mock(ISeckillVoucherService.class),mock(OrderMessageSender.class),new ReconcileRecords(sessions.getMapper(CoreReconciliationMapper.class)));
        settlement=new CoreOrderSettlement(cases.orders,coordinator,core,metrics);records=cases.proxy(new FailureRecords(cases.failures,core,metrics));
        var inspector=new ReplayInspector(cases.orders,cases.monthly,redis,new OrderRouteGuard(cases.runtime));
        requests=new ReplayRequests(cases.failures,cases.tasks,inspector,recovery,cases.tx.getTransactionManager());
        handler=new OrderMessageHandler(transactions,settlement,records,cases.tasks,cases.failures,metrics);
        var api=MQClientManager.getInstance().getOrCreateMQClientInstance(admin).getMQClientAPIImpl();
        for(String topic:List.of(core.getTopic(),recovery.getReplayTopic(),tag+"_backlog")){var config=new TopicConfig(topic);config.setReadQueueNums(4);config.setWriteQueueNums(4);config.setAttributes(Map.of("+message.type","NORMAL"));api.createTopic(host+":10911","TBW102",config,10000);}
        for(String group:groups()){var config=new SubscriptionGroupConfig();config.setGroupName(group);config.setRetryMaxTimes(0);config.setConsumeFromMinEnable(true);api.createSubscriptionGroup(host+":10911",config,10000);}
        await(()->{try{return !admin.fetchSubscribeMessageQueues(core.getTopic()).isEmpty();}catch(Exception ignored){return false;}},20000,"private topic route");
        consumer=ClientServiceProvider.loadService().newPushConsumerBuilder().setClientConfiguration(RocketOrderMessageSender.configuration(core))
                .setConsumerGroup(core.getConsumerGroup()).setConsumptionThreadCount(8).setSubscriptionExpressions(Map.of(core.getTopic(),new FilterExpression("*")))
                .setMessageListener(this::handle).build();
        sender=new RocketOrderMessageSender(core,metrics);replay=new ReplayTransport(recovery,core,handler,metrics);replay.connect();
        reader=new RocketDlqReader(recovery,core);archiver=new DlqArchiver(reader,records,cases.failures,recovery,metrics);
        worker=new ReplayWorker(cases.tasks,cases.failures,inspector,new RecoveryPermit(template,recovery,core,metrics),replay,recovery,metrics);
        System.out.println("FINAL_ACCEPTANCE_READY private-schema="+schema+" prefix="+tag);
    }
    ConsumeResult handle(org.apache.rocketmq.client.apis.message.MessageView view) {
        var result=handler.consume(view,false);
        if(result==ConsumeResult.SUCCESS){try{var buffer=view.getBody().duplicate();byte[] bytes=new byte[buffer.remaining()];buffer.get(bytes);long id=Long.parseLong(ReservationCodec.decode(bytes).getOrderId());completed.putIfAbsent(id,System.nanoTime());}catch(RuntimeException ignored){}}
        return result;
    }
    List<String> groups(){return List.of(core.getConsumerGroup(),recovery.getReplayConsumerGroup(),recovery.getDlqReaderGroup(),tag+"_admin",tag+"_backlog_consumer");}
    Connection adminConnection() throws SQLException {return DriverManager.getConnection("jdbc:mysql://"+host+":"+port+"/mysql?useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=15000",user,password);}
    void prepare(long voucher,int stock) throws Exception {
        try(var connection=DriverManager.getConnection(url,user,password);var statement=connection.prepareStatement("INSERT INTO tb_seckill_voucher(voucher_id,stock) VALUES(?,?)")){statement.setLong(1,voucher);statement.setInt(2,stock);statement.executeUpdate();}
        long now=System.currentTimeMillis();template.opsForValue().set(redis.keys(Long.toString(voucher)).get(8),new ObjectMapper().writeValueAsString(Map.of("state","ACTIVE","version",1,"beginMs",now-60000,"endMs",now+3600000,"status",1)));redis.initialize(voucher,stock);
    }
    Reservation reserve(long voucher) {
        var reservation=cases.reservation(sequence.incrementAndGet());reservation.setVoucherId(Long.toString(voucher));
        var detail=new org.javaup.model.SeckillVoucherFullModel().setVoucherId(voucher).setStatus(1).setBeginTime(LocalDateTime.now().minusMinutes(1)).setEndTime(LocalDateTime.now().plusHours(1));
        return redis.reserve(reservation,detail);
    }
    void round(String name,long voucher,int stock,int count,int concurrency,boolean measured) throws Exception {
        prepare(voucher,stock);var executor=Executors.newFixedThreadPool(concurrency);var accepted=new ConcurrentLinkedQueue<Reservation>();var ack=new ConcurrentLinkedQueue<Long>();var rejected=new AtomicInteger();var unknown=new AtomicInteger();
        long begin=System.nanoTime();
        try {
            var jobs=new ArrayList<Future<?>>();
            for(int n=0;n<count;n++)jobs.add(executor.submit(()->{
                long start=System.nanoTime();Reservation reservation;
                try{reservation=reserve(voucher);}catch(RedisReservations.WaitlistAvailableException soldOut){rejected.incrementAndGet();return;}
                accepted.add(reservation);starts.put(Long.parseLong(reservation.getOrderId()),start);
                try{sender.send(reservation);ack.add(System.nanoTime()-start);}catch(Exception error){unknown.incrementAndGet();}
            }));
            for(var job:jobs)job.get(90,TimeUnit.SECONDS);
            await(()->accepted.stream().allMatch(r->completed.containsKey(Long.parseLong(r.getOrderId()))),90000,"round completion "+name);
            long end=System.nanoTime();int expected=Math.min(count,stock);check(accepted.size()==expected && rejected.get()==count-expected,"admission count "+name);
            verify(voucher,stock,expected);
            var endToEnd=accepted.stream().map(r->completed.get(Long.parseLong(r.getOrderId()))-starts.get(Long.parseLong(r.getOrderId()))).toList();
            var row=new LinkedHashMap<String,Object>();row.put("scenario",name);row.put("concurrency",concurrency);row.put("requests",count);row.put("stock",stock);row.put("created",expected);row.put("soldOut",rejected.get());row.put("sendUnknown",unknown.get());
            row.put("elapsedSeconds",round3((end-begin)/1e9));row.put("committedOrdersPerSecond",round3(expected/((end-begin)/1e9)));row.put("reserveToSendAckMs",stats(ack));row.put("reserveToSettlementMs",stats(endToEnd));row.put("inventoryAndIndexVerified",true);
            if(measured)rounds.add(row);System.out.println("FINAL_ACCEPTANCE_ROUND "+new ObjectMapper().writeValueAsString(row));
        } finally {executor.shutdownNow();executor.awaitTermination(5,TimeUnit.SECONDS);}
    }
    long scalar(String sql,long value) throws Exception {
        try(var connection=DriverManager.getConnection(url,user,password);var statement=connection.prepareStatement(sql)){statement.setLong(1,value);try(var rows=statement.executeQuery()){rows.next();return rows.getLong(1);}}
    }
    void verify(long voucher,int initial,int created) throws Exception {
        check(scalar("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=?",voucher)==initial-created,"MySQL stock");check(Integer.toString(initial-created).equals(redis.stockValue(voucher)),"Redis stock");
        check(scalar("SELECT COUNT(*) FROM tb_order_process WHERE voucher_id=? AND status='CREATED' AND redis_synced=1",voucher)==created,"committed and settled processes");
        long orders=0;for(String month:cases.runtime.registeredMonths())orders+=scalar("SELECT COUNT(*) FROM tb_voucher_order_"+month+" WHERE voucher_id=?",voucher);
        check(orders==created,"formal order count");long indexes=scalar("SELECT COUNT(*) FROM tb_user_order_index_0 WHERE voucher_id=?",voucher)+scalar("SELECT COUNT(*) FROM tb_user_order_index_1 WHERE voucher_id=?",voucher);check(indexes==created,"index count");
    }
    MessageFailure archived(Reservation r) throws Exception {
        AtomicReference<MessageFailure> found=new AtomicReference<>();
        await(()->{archiver.tick();var rows=cases.failures.selectList(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<MessageFailure>().eq("order_id",r.getOrderId()).eq("in_dlq",1));if(rows.isEmpty())return false;found.set(rows.get(0));return true;},30000,"real dead-letter archive");return found.get();
    }
    void recover(Reservation r,MessageFailure failure) throws Exception {
        var request=requests.create(List.of(failure.getId()),7).get(0);check("CREATED".equals(request.code()),"eligible recovery task");var task=cases.tasks.byFailure(failure.getId());worker.tick();
        await(()->{var process=cases.orders.find(Long.parseLong(r.getOrderId()));return process!=null && "CREATED".equals(process.getStatus()) && process.isRedisSynced();},30000,"controlled replay commit");
        cases.due(task.getId());worker.tick();check("SUCCEEDED".equals(cases.tasks.selectById(task.getId()).getStatus()),"recovery terminal verification");
    }
    void rollbackAndReplay() throws Exception {
        long voucher=301;prepare(voucher,5);var r=reserve(voucher);failAfterWrite.add(Long.parseLong(r.getOrderId()));sender.send(r);var failure=archived(r);
        check(scalar("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=?",voucher)==5,"rolled-back inventory");
        check(scalar("SELECT COUNT(*) FROM tb_order_process WHERE voucher_id=?",voucher)==0,"rolled-back process");check(redis.valid(r),"original reservation retained after rollback");
        recover(r,failure);verify(voucher,5,1);pass("rollback-after-order-and-index-write","异常注入发生在订单、索引和状态写入后；同库事务回滚，再经真实死信与独立重放成单");
    }
    void backlogDrain() throws Exception {
        long voucher=305;int count=32;prepare(voucher,count);var accepted=new ArrayList<Reservation>();
        var props=new CoreSeckillProperties();props.setEnabled(true);props.setEndpoints(core.getEndpoints());props.setTopic(tag+"_backlog");props.setSendTimeoutMillis(5000);
        var backlogSender=new RocketOrderMessageSender(props,metrics);
        try {for(int i=0;i<count;i++){var r=reserve(voucher);accepted.add(r);backlogSender.send(r);}}
        finally{backlogSender.close();}
        check(scalar("SELECT COUNT(*) FROM tb_order_process WHERE voucher_id=?",voucher)==0,"backlog must precede its consumer");
        long start=System.nanoTime();
        backlogConsumer=ClientServiceProvider.loadService().newPushConsumerBuilder().setClientConfiguration(RocketOrderMessageSender.configuration(core))
                .setConsumerGroup(tag+"_backlog_consumer").setConsumptionThreadCount(8).setSubscriptionExpressions(Map.of(tag+"_backlog",new FilterExpression("*")))
                .setMessageListener(this::handle).build();
        await(()->accepted.stream().allMatch(r->completed.containsKey(Long.parseLong(r.getOrderId()))),60000,"dedicated backlog drain");
        double seconds=(System.nanoTime()-start)/1e9;verify(voucher,count,count);
        backlog=Map.of("queuedAndConfirmed",count,"createdBeforeConsumerStart",0,"createdAfterDrain",count,"includesConsumerStartupAndAssignment",true,"drainSeconds",round3(seconds),"committedOrdersPerSecond",round3(count/seconds));
        System.out.println("FINAL_ACCEPTANCE_BACKLOG "+new ObjectMapper().writeValueAsString(backlog));
    }
    void databaseOutageAndArchive() throws Exception {
        long voucher=302;prepare(voucher,5);var r=reserve(voucher);var pool=(SwitchablePool)cases.source;
        double before=counter("seckill.core.failure.archive","result","unavailable");pool.unavailable=true;
        try{sender.send(r);await(()->counter("seckill.core.failure.archive","result","unavailable")>before,15000,"isolated database acquisition failure");}finally{pool.unavailable=false;}
        check(scalar("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=?",voucher)==5,"failed acquisition did not deduct stock");
        recover(r,archived(r));verify(voucher,5,1);pass("database-connection-unavailable","仅对测试连接池注入连接异常；失败记录当时也无法写入，恢复后从真实死信补档并重放");
    }
    void duplicateDelivery() throws Exception {
        long voucher=303;prepare(voucher,5);var r=reserve(voucher);double before=counter("seckill.core.consume","lane","normal","result","CREATED");
        for(int n=0;n<3;n++)sender.send(r);
        await(()->counter("seckill.core.consume","lane","normal","result","CREATED")>=before+3,30000,"three real duplicate deliveries");verify(voucher,5,1);pass("duplicate-delivery","同一原订单向真实 Topic 投递三次，正式库存只扣一次，订单和用户索引均只有一条");
    }
    void cancelBeforeLateMessage() throws Exception {
        long voucher=304;prepare(voucher,5);var r=reserve(voucher);settlement.synchronize(transactions.cancel(r,false));double before=counter("seckill.core.consume","lane","normal","result","CANCELED");sender.send(r);
        await(()->counter("seckill.core.consume","lane","normal","result","CANCELED")>before,30000,"late message after committed cancellation");verify(voucher,5,0);pass("cancel-before-late-message","先提交取消并释放原预扣，再真实投递迟到消息，订单不重新成单且库存不重复回补");
    }
    double counter(String name,String... tags){var counter=metrics.find(name).tags(tags).counter();return counter==null?0:counter.count();}
    void pass(String name,String description){faults.add(Map.of("scenario",name,"passed",true,"description",description));System.out.println("FINAL_ACCEPTANCE_FAULT_PASS "+name);}
    void report(String status,String error) throws Exception {
        var report=new LinkedHashMap<String,Object>();report.put("status",status);report.put("recordedAt",Instant.now().toString());report.put("runId",runId);report.put("host",host);
        report.put("scope","真实 Redis Lua预扣→RocketMQ→MyBatis-Plus/ShardingSphere事务→Redis结算；不包含HTTP、登录、入口限流及发号吞吐");
        report.put("loadModel","有界并发客户端，收到发送确认后再提交下一请求，最后等待已受理订单结算；非饱和容量测试");report.put("consumerThreads",8);report.put("poolSize",8);report.put("reservationSeconds",600);report.put("sendTimeoutMillis",5000);
        report.put("testConsumerRetryMaxTimes",0);report.put("testReplaySharedQps",recovery.getSharedQps());report.put("testReplayCooldownMillis",recovery.getCooldownMillis());
        report.put("timerMaximumScope","Micrometer rolling window; sample max is stored in each round's latency arrays summary");
        report.put("rounds",rounds);report.put("backlogDrain",backlog);report.put("faults",faults);if(error!=null)report.put("error",error);
        var stages=new ArrayList<Map<String,Object>>();
        for(var meter:metrics.getMeters())if(meter instanceof io.micrometer.core.instrument.Timer timer && (meter.getId().getName().startsWith("seckill.core.consume.") || meter.getId().getName().equals("hikaricp.connections.acquire"))){
            var tags=new TreeMap<String,String>();meter.getId().getTags().forEach(t->tags.put(t.getKey(),t.getValue()));stages.add(Map.of("name",meter.getId().getName(),"tags",tags,"count",timer.count(),"totalMs",timer.totalTime(TimeUnit.MILLISECONDS),"maxMs",timer.max(TimeUnit.MILLISECONDS)));}
        report.put("observedTimers",stages);new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(WORK.resolve("report.json").toFile(),report);
    }
    void resourceState(String state) throws Exception {Files.writeString(WORK.resolve("resources.properties"),"runId="+runId+"\ntag="+tag+"\nschema="+schema+"\nstate="+state+"\n",StandardCharsets.UTF_8);}
    void cleanup() throws Exception {
        var errors=new ArrayList<String>();if(cases!=null && cases.source instanceof SwitchablePool pool)pool.unavailable=false;
        for(AutoCloseable resource:List.of((AutoCloseable)()->{if(consumer!=null)consumer.close();},()->{if(backlogConsumer!=null)backlogConsumer.close();},()->{if(replay!=null)replay.close();},()->{if(sender!=null)sender.close();},()->{if(reader!=null)reader.close();}))try{resource.close();}catch(Exception error){errors.add("client close");}
        if(template!=null)try {
            var keys=new ArrayList<String>();try(var cursor=template.scan(ScanOptions.scanOptions().match(tag+":*").count(200).build())){cursor.forEachRemaining(keys::add);}
            if(!keys.isEmpty())template.delete(keys);
            try(var cursor=template.scan(ScanOptions.scanOptions().match(tag+":*").count(200).build())){if(cursor.hasNext())errors.add("Redis keys remain");}
        }catch(Exception error){errors.add("Redis cleanup unverified");}
        if(adminStarted){var api=MQClientManager.getInstance().getOrCreateMQClientInstance(admin).getMQClientAPIImpl();
            var topics=new HashSet<String>(List.of(core.getTopic(),recovery.getReplayTopic(),tag+"_backlog"));try{api.getTopicListFromNameServer(3000).getTopicList().stream().filter(t->t.contains(tag)).forEach(topics::add);}catch(Exception error){errors.add("topic listing");}
            for(String topic:topics)if(topic.contains(tag) && topic.matches("[%A-Za-z0-9_+\\-]+")){try{api.deleteTopicInBroker(host+":10911",topic,3000);}catch(Exception ignored){}try{api.deleteTopicInNameServer(host+":9876",topic,3000);}catch(Exception ignored){}}
            for(String group:groups())try{api.deleteSubscriptionGroup(host+":10911",group,true,3000);}catch(Exception ignored){}
            try{if(api.getTopicListFromNameServer(3000).getTopicList().stream().anyMatch(t->t.contains(tag)))errors.add("topics remain");if(api.getAllSubscriptionGroup(host+":10911",3000).getSubscriptionGroupTable().keySet().stream().anyMatch(g->g.startsWith(tag)))errors.add("groups remain");}catch(Exception error){errors.add("MQ cleanup unverified");}admin.shutdown();
        }
        if(cases!=null){try{if(cases.runtime!=null)cases.runtime.close();}catch(Exception error){errors.add("runtime close");}finally{if(cases.source!=null)cases.source.close();}}
        if(redisFactory!=null)redisFactory.destroy();
        if(schemaCreated){if(!schema.equals("xyqg_test_final_"+runId))throw new AssertionError("Unsafe schema cleanup");try(var connection=adminConnection();var statement=connection.createStatement()){statement.execute("DROP DATABASE IF EXISTS "+schema);try(var verify=connection.prepareStatement("SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME=?")){verify.setString(1,schema);try(var rows=verify.executeQuery()){rows.next();if(rows.getLong(1)!=0)errors.add("schema remains");}}}catch(Exception error){errors.add("schema cleanup unverified");}}
        String cleanupState=errors.isEmpty()?"REMOVED":"CHECK_REQUIRED";resourceState(cleanupState);
        Path reportFile=WORK.resolve("report.json");
        if(Files.exists(reportFile)) {
            var json=new ObjectMapper();var saved=json.readTree(reportFile.toFile());
            if(runId.equals(saved.path("runId").asText())){((com.fasterxml.jackson.databind.node.ObjectNode)saved).put("cleanupState",cleanupState);json.writerWithDefaultPrettyPrinter().writeValue(reportFile.toFile(),saved);}
        }
        if(!errors.isEmpty())throw new IllegalStateException("Owned resource cleanup incomplete: "+errors);System.out.println("FINAL_ACCEPTANCE_TEMP_RESOURCES_REMOVED "+tag);
    }
    static Map<String,Object> stats(Collection<Long> samples) {
        if(samples.isEmpty())return Map.of("samples",0);var sorted=samples.stream().sorted().toList();double average=samples.stream().mapToDouble(Long::doubleValue).average().orElseThrow()/1e6;
        return Map.of("samples",samples.size(),"mean",round3(average),"p50",percentile(sorted,.5),"p95",percentile(sorted,.95),"p99",percentile(sorted,.99),"max",round3(sorted.get(sorted.size()-1)/1e6));
    }
    static double percentile(List<Long> values,double fraction){return round3(values.get(Math.max(0,(int)Math.ceil(values.size()*fraction)-1))/1e6);}
    static double round3(double value){return Math.round(value*1000)/1000.0;}
    static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    static void await(BooleanSupplier condition,long millis,String description) throws Exception {long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(millis);do{if(condition.getAsBoolean())return;Thread.sleep(100);}while(System.nanoTime()<deadline);throw new AssertionError("Timed out: "+description);}
}
