package org.javaup.orders;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.rocketmq.client.apis.*;
import org.apache.rocketmq.client.apis.consumer.*;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.apache.rocketmq.client.consumer.DefaultMQPullConsumer;
import org.apache.rocketmq.client.impl.MQClientManager;
import org.apache.rocketmq.common.TopicConfig;
import org.apache.rocketmq.remoting.protocol.subscription.SubscriptionGroupConfig;
import org.javaup.mapper.*;
import org.javaup.persistence.MyBatisTestSupport;
import org.javaup.reconciliation.ReconcileRecords;
import org.javaup.recovery.*;
import org.javaup.seckill.*;
import org.javaup.service.ISeckillVoucherService;
import org.javaup.waitlist.*;
import org.springframework.data.redis.connection.*;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import static org.mockito.Mockito.*;

/** Own schema, Redis namespace, two topics and four groups; never uses business subscriptions. */
@SuppressWarnings("deprecation")
public final class RecoveryBrokerIntegrationHarness {
    public static void main(String[] args) throws Exception {
        if(args.length!=3 || !args[0].matches("[a-zA-Z0-9.-]+") || !args[1].matches("[0-9]{1,5}"))throw new IllegalArgumentException("host port username required");
        org.springframework.boot.logging.LoggingSystem.get(RecoveryBrokerIntegrationHarness.class.getClassLoader())
                .setLogLevel(DlqArchiver.class.getName(),org.springframework.boot.logging.LogLevel.DEBUG);
        String host=args[0],password=System.getenv("XYQG_MYSQL_CHECK_PASSWORD");if(password==null)throw new IllegalStateException("Missing MySQL test password");
        String uuid=UUID.randomUUID().toString().replace("-",""),tag="it_recovery_"+uuid.substring(0,16),schema="xyqg_test_replay_"+uuid;
        String replayTopic=tag+"_replay",poisonTopic=tag+"_poison",replayGroup=tag+"_replay_group",poisonGroup=tag+"_poison_group",readerGroup=tag+"_reader_group",adminGroup=tag+"_admin";
        String query="?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=5000&socketTimeout=15000",base="jdbc:mysql://"+host+":"+args[1]+"/";
        var adminClient=new DefaultMQPullConsumer(adminGroup);adminClient.setNamesrvAddr(host+":9876");adminClient.setInstanceName(tag);adminClient.setMqClientApiTimeout(3000);
        var core=new CoreSeckillProperties();core.setEnabled(true);core.setEndpoints(host+":8081");core.setTopic(poisonTopic);core.setConsumerGroup(poisonGroup);core.setRedisPrefix(tag);
        var props=new RecoveryProperties();props.setNameserver(host+":9876");props.setReplayTopic(replayTopic);props.setReplayConsumerGroup(replayGroup);props.setDlqReaderGroup(readerGroup);
        var redisConfig=new RedisStandaloneConfiguration(host,6379);String redisPassword=System.getenv("XYQG_REDIS_CHECK_PASSWORD");if(redisPassword!=null && !redisPassword.isBlank())redisConfig.setPassword(redisPassword);
        var factory=new LettuceConnectionFactory(redisConfig);factory.afterPropertiesSet();factory.start();
        var template=new StringRedisTemplate(factory);template.afterPropertiesSet();var redis=new RedisReservations(template,new com.fasterxml.jackson.databind.ObjectMapper(),core);
        ReplayMySqlIntegrationHarness.Cases cases=new ReplayMySqlIntegrationHarness.Cases(base+schema+query,args[2],password);
        ReplayTransport transport=null;PushConsumer poisonConsumer=null;Producer poisonProducer=null;RocketDlqReader dlq=null;boolean schemaCreated=false,adminStarted=false;
        var metric=new SimpleMeterRegistry();
        var resourceFile=java.nio.file.Path.of(".work/recovery-broker/resources.properties");java.nio.file.Files.createDirectories(resourceFile.getParent());
        java.nio.file.Files.writeString(resourceFile,"tag="+tag+"\nschema="+schema+"\nredisPrefix="+tag+"\nstate=RUNNING\n");
        try(var db=DriverManager.getConnection(base+"mysql"+query,args[2],password)){
            Throwable primary=null;
            try{
                try(var statement=db.createStatement()){statement.execute("CREATE DATABASE "+schema+" CHARACTER SET utf8mb4");schemaCreated=true;}
                cases.init();cases.reset();var sessions=MyBatisTestSupport.sessions(cases.runtime.dataSource());
                var records=cases.proxy(new FailureRecords(cases.failures,core,metric));
                var transactions=cases.proxy(new CoreOrderTransactionService(cases.orders,redis,mock(WaitlistQualification.class)));
                var coordinator=new CoreWaitlistCoordinator(redis,mock(RedisWaitlistStore.class),mock(ISeckillVoucherService.class),mock(OrderMessageSender.class),new ReconcileRecords(sessions.getMapper(CoreReconciliationMapper.class)));
                var settlement=new CoreOrderSettlement(cases.orders,coordinator,core,metric);
                var inspector=new ReplayInspector(cases.orders,cases.monthly,redis,new OrderRouteGuard(cases.runtime));
                var requests=cases.proxy(new ReplayRequests(cases.failures,cases.tasks,inspector,props,cases.tx.getTransactionManager()));
                var handler=new OrderMessageHandler(transactions,settlement,records,cases.tasks,cases.failures,metric);
                adminClient.start();adminStarted=true;
                var api=MQClientManager.getInstance().getOrCreateMQClientInstance(adminClient).getMQClientAPIImpl();
                for(String topic:List.of(replayTopic,poisonTopic)){
                    var config=new TopicConfig(topic);config.setReadQueueNums(1);config.setWriteQueueNums(1);config.setAttributes(Map.of("+message.type","NORMAL"));
                    api.createTopic(host+":10911","TBW102",config,3000);
                }
                for(String group:List.of(replayGroup,poisonGroup,readerGroup,adminGroup)){
                    var config=new SubscriptionGroupConfig();config.setGroupName(group);config.setRetryMaxTimes(0);config.setConsumeFromMinEnable(true);api.createSubscriptionGroup(host+":10911",config,3000);
                }
                await(()->{try{return !adminClient.fetchSubscribeMessageQueues(replayTopic).isEmpty();}catch(Exception e){return false;}},20000,"temporary topic route");
                var window=new RedisReservations.Window(System.currentTimeMillis()-60000,System.currentTimeMillis()+3600000,1);
                template.opsForValue().set(redis.keys("42").get(8),new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("state","ACTIVE","version",1,"beginMs",window.beginMs(),"endMs",window.endMs(),"status",1)));
                redis.initialize(42,100);
                var voucher=new org.javaup.model.SeckillVoucherFullModel().setVoucherId(42L).setStatus(1).setBeginTime(java.time.LocalDateTime.now().minusMinutes(1)).setEndTime(java.time.LocalDateTime.now().plusHours(1));
                var r=redis.reserve(cases.reservation(31),voucher);
                records.capture(ReservationCodec.encode(r).getBytes(StandardCharsets.UTF_8),"original-isolated-failure","隔离故障演练");
                var failure=cases.failures.selectList(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<MessageFailure>().eq("order_id",r.getOrderId())).get(0);
                requests.create(List.of(failure.getId()),7);var task=cases.tasks.byFailure(failure.getId());
                transport=new ReplayTransport(props,core,handler,metric);transport.connect();
                var worker=new ReplayWorker(cases.tasks,cases.failures,inspector,new RecoveryPermit(template,props,core,metric),transport,props,metric);
                worker.tick();await(()->{var p=cases.orders.find(Long.parseLong(r.getOrderId()));return p!=null && "CREATED".equals(p.getStatus()) && p.isRedisSynced();},30000,"real replay consumption and Redis confirmation");
                cases.due(task.getId());worker.tick();check("SUCCEEDED".equals(cases.tasks.selectById(task.getId()).getStatus()),"MySQL terminal result must close the task");
                check(cases.stock()==99 && "99".equals(redis.stockValue(42)),"one successful replay must deduct one inventory unit");
                String message=transport.send(task,r);await(()->metric.get("seckill.core.consume").tag("lane","replay").tag("result","CREATED").counter().count()>=2,15000,"duplicate real replay");
                check(cases.stock()==99,"duplicate Broker delivery must not deduct again");System.out.println("BROKER_RECOVERY_PASS real-replay-duplicate-idempotence");
                var canceled=redis.reserve(cases.reservation(32),voucher);records.capture(ReservationCodec.encode(canceled).getBytes(StandardCharsets.UTF_8),"cancel-race","隔离取消竞争");
                var f2=cases.failures.selectList(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<MessageFailure>().eq("order_id",canceled.getOrderId())).get(0);requests.create(List.of(f2.getId()),7);var t2=cases.tasks.byFailure(f2.getId());
                settlement.synchronize(transactions.cancel(canceled,false));worker.tick();check("SKIPPED".equals(cases.tasks.selectById(t2.getId()).getStatus()),"canceled request must be skipped");
                transport.send(t2,canceled);await(()->metric.find("seckill.core.consume").tag("lane","replay").tag("result","CANCELED").counter()!=null,15000,"late replay after cancellation");
                check(cases.stock()==99 && "99".equals(redis.stockValue(42)),"late canceled replay must not reopen or re-deduct stock");System.out.println("BROKER_RECOVERY_PASS real-cancel-late-message");
                var provider=ClientServiceProvider.loadService();poisonConsumer=provider.newPushConsumerBuilder().setClientConfiguration(RocketOrderMessageSender.configuration(core)).setConsumerGroup(poisonGroup)
                        .setConsumptionThreadCount(1).setSubscriptionExpressions(Map.of(poisonTopic,new FilterExpression("*"))).setMessageListener(view->{System.out.println("BROKER_RECOVERY_POISON_ATTEMPT "+view.getDeliveryAttempt());return ConsumeResult.FAILURE;}).build();
                poisonProducer=provider.newProducerBuilder().setClientConfiguration(RocketOrderMessageSender.configuration(core)).setTopics(poisonTopic).build();
                poisonProducer.send(provider.newMessageBuilder().setTopic(poisonTopic).setBody("{invalid-isolated}".getBytes(StandardCharsets.UTF_8)).build());
                dlq=new RocketDlqReader(props,core);var archiver=new DlqArchiver(dlq,records,cases.failures,props,metric);
                await(()->{archiver.tick();return cases.failures.selectCount(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<MessageFailure>().eq("in_dlq",1).eq("malformed",1))>0;},60000,"real dead-letter archive");
                check(cases.stock()==99,"dead-letter archive must not change stock");System.out.println("BROKER_RECOVERY_PASS real-dlq-page-archive");
            }catch(Exception|AssertionError error){primary=error;throw error;}finally{
                var cleanup=new ArrayList<String>();
                closeQuietly(poisonConsumer);closeQuietly(poisonProducer);closeQuietly(transport);if(dlq!=null)dlq.close();
                try{
                    var keys=template.keys(tag+":*");if(keys!=null && !keys.isEmpty())template.delete(keys);
                    var remaining=template.keys(tag+":*");if(remaining!=null && !remaining.isEmpty())cleanup.add("Redis keys remain");
                }catch(Exception error){cleanup.add("Redis cleanup not verified");}finally{factory.destroy();}
                if(adminStarted){
                    var api=MQClientManager.getInstance().getOrCreateMQClientInstance(adminClient).getMQClientAPIImpl();
                    var topics=new HashSet<String>(List.of(replayTopic,poisonTopic));try{topics.addAll(api.getTopicListFromNameServer(3000).getTopicList().stream().filter(t->t.contains(tag)).toList());}catch(Exception ignored){}
                    for(String topic:topics)if(topic.contains(tag) && topic.matches("[%A-Za-z0-9_+\\-]+")){
                        try{api.deleteTopicInBroker(host+":10911",topic,3000);}catch(Exception ignored){}
                        try{api.deleteTopicInNameServer(host+":9876",topic,3000);}catch(Exception ignored){}
                    }
                    for(String group:List.of(replayGroup,poisonGroup,readerGroup,adminGroup))try{api.deleteSubscriptionGroup(host+":10911",group,true,3000);}catch(Exception ignored){}
                    try{
                        if(api.getTopicListFromNameServer(3000).getTopicList().stream().anyMatch(t->t.contains(tag)))cleanup.add("MQ topics remain");
                        var groups=api.getAllSubscriptionGroup(host+":10911",3000).getSubscriptionGroupTable();
                        if(groups.keySet().stream().anyMatch(g->g.startsWith(tag)))cleanup.add("MQ groups remain");
                    }catch(Exception error){cleanup.add("MQ cleanup not verified");}
                    adminClient.shutdown();
                }
                try{if(cases.runtime!=null)cases.runtime.close();}catch(Exception error){cleanup.add("test runtime close failed");}finally{if(cases.source!=null)cases.source.close();}
                if(schemaCreated){
                    if(!schema.matches("xyqg_test_replay_[a-f0-9]{32}"))throw new AssertionError("Unsafe cleanup schema");
                    try(var statement=db.createStatement()){statement.execute("DROP DATABASE "+schema);}catch(Exception error){cleanup.add("test schema cleanup failed");}
                    try(var verify=db.prepareStatement("SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME=?")){
                        verify.setString(1,schema);try(var rows=verify.executeQuery()){rows.next();if(rows.getInt(1)!=0)cleanup.add("test schema remains");}
                    }
                }
                java.nio.file.Files.writeString(resourceFile,"tag="+tag+"\nschema="+schema+"\nredisPrefix="+tag+"\nstate="+(cleanup.isEmpty()?"REMOVED":"CHECK_REQUIRED")+"\n");
                if(cleanup.isEmpty())System.out.println("BROKER_RECOVERY_TEMP_RESOURCES_REMOVED tag="+tag+" schema="+schema);
                else{var error=new IllegalStateException("Isolated cleanup incomplete: "+cleanup);if(primary!=null)primary.addSuppressed(error);else throw error;}
            }
        }
    }
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static void await(BooleanSupplier condition,long millis,String operation) throws Exception {long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(millis);do{if(condition.getAsBoolean())return;Thread.sleep(250);}while(System.nanoTime()<end);throw new AssertionError("Timed out: "+operation);}
    private static void closeQuietly(AutoCloseable value){if(value!=null)try{value.close();}catch(Exception ignored){}}
}
