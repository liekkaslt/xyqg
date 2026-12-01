package org.javaup.reconciliation;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.javaup.database.*;
import org.javaup.mapper.*;
import org.javaup.orders.MonthlyOrderRuntime;
import org.javaup.seckill.*;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.util.*;
import java.util.function.Consumer;

@Component
@EnableConfigurationProperties(ReconciliationProperties.class)
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class CoreReconciliationJob {
    private static final Logger log=LoggerFactory.getLogger(CoreReconciliationJob.class);
    private final CoreReconciliationMapper mapper;
    private final CoreReconcileCursorMapper cursors;
    private final CoreOrderProcessMapper processes;
    private final CoreStockMapper stocks;
    private final CorePhysicalDatabase physical;
    private final MonthlyOrderRuntime runtime;
    private final RedisReservations redis;
    private final CoreReconciliationService service;
    private final ReconciliationProperties properties;
    private final ObjectMapper json=new ObjectMapper();
    public CoreReconciliationJob(CoreReconciliationMapper mapper,CoreReconcileCursorMapper cursors,CoreOrderProcessMapper processes,
            CoreStockMapper stocks,CorePhysicalDatabase physical,MonthlyOrderRuntime runtime,RedisReservations redis,
            CoreReconciliationService service,ReconciliationProperties properties) {
        this.mapper=mapper;this.cursors=cursors;this.processes=processes;this.stocks=stocks;this.physical=physical;
        this.runtime=runtime;this.redis=redis;this.service=service;this.properties=properties;
    }
    @Scheduled(initialDelay=15000,fixedDelayString="${seckill.reconciliation.delay-millis:10000}")
    public void reconcile() {
        if(!properties.isEnabled()) return;
        scan("PROCESS",this::processes);
        scan("ORDERS",this::orders);
        scan("INDEX_0",c->indexes(c,0));scan("INDEX_1",c->indexes(c,1));
        scan("REDIS",this::reservations);
        try { service.work(); } catch(Exception e) { log.warn("CORE_RECONCILE_WORK_RETRY",e); }
    }
    private void scan(String key,Consumer<ReconcileCursor> action) {
        String token=UUID.randomUUID().toString();ReconcileCursor cursor=null;
        try {
            mapper.ensureCursor(key);
            if(mapper.claimCursor(key,token,properties.getLeaseSeconds())!=1) return;
            cursor=cursors.selectById(key);
            if(cursor==null || !token.equals(cursor.getLeaseToken())) { cursor=null;return; }
            cursor.setLastError("");
            action.accept(cursor);
        } catch(Exception e) {
            if(cursor!=null) cursor.setLastError("扫描暂未完成，将从已保存进度重试，请检查后端日志");
            log.warn("CORE_RECONCILE_SCAN_RETRY scan={}",key,e);
        } finally {
            if(cursor!=null) {
                try { mapper.saveCursor(cursor); }
                finally { mapper.releaseCursor(key,token); }
            }
        }
    }
    private void processes(ReconcileCursor c) {
        List<OrderProcess> page=processes.selectList(new LambdaQueryWrapper<OrderProcess>()
                .gt(OrderProcess::getOrderId,c.getLastId()).orderByAsc(OrderProcess::getOrderId).last("LIMIT "+properties.getBatchSize()));
        if(page.isEmpty()) { c.setLastId(0L);cycle(c);return; }
        for(var p:page) { service.inspectOrder(p.getOrderId());c.setLastId(p.getOrderId()); }
    }
    private void orders(ReconcileCursor c) {
        List<String> months=runtime.registeredMonths().stream().sorted().toList();
        if(months.isEmpty()) return;
        if(c.getResourceKey().isEmpty()) c.setResourceKey(months.get(0));
        if(!months.contains(c.getResourceKey())) throw new IllegalStateException("已保存的订单月表不在目录中");
        var page=physical.mapper().orderPage(new SqlTableName("tb_voucher_order_"+c.getResourceKey()),c.getLastId(),properties.getBatchSize());
        if(page.isEmpty()) {
            int next=months.indexOf(c.getResourceKey())+1;
            c.setLastId(0L);c.setResourceKey(months.get(next%months.size()));
            if(next==months.size()) cycle(c);
        } else for(var row:page) { service.inspectPhysicalOrder(row,c.getResourceKey());c.setLastId(row.getId()); }
    }
    private void indexes(ReconcileCursor c,int shard) {
        var page=physical.mapper().indexPage(new SqlTableName("tb_user_order_index_"+shard),c.getLastUserId(),c.getLastId(),properties.getBatchSize());
        if(page.isEmpty()) { c.setLastUserId(0L);c.setLastId(0L);cycle(c);return; }
        for(var row:page) { service.inspectIndex(row);c.setLastUserId(row.getUserId());c.setLastId(row.getOrderId()); }
    }
    private void reservations(ReconcileCursor c) {
        long voucher=0;
        try {
            if(c.getResourceKey().isEmpty()) {
                var ids=stocks.voucherIds(c.getLastId(),1);
                if(ids.isEmpty()) { c.setLastId(0L);cycle(c);return; }
                c.setResourceKey(Long.toString(ids.get(0)));c.setRedisCursor("0");
            }
            voucher=Long.parseLong(c.getResourceKey());service.inspectStock(voucher);
            List<String> traces;
            if(c.getPendingTraces()==null || c.getPendingTraces().isEmpty()) {
                var page=redis.scan(voucher,c.getRedisCursor(),properties.getBatchSize());
                traces=page.traces();c.setPendingNextCursor(page.cursor());
                c.setPendingTraces(json.writeValueAsString(traces));
            } else traces=json.readValue(c.getPendingTraces(),new TypeReference<List<String>>(){});
            // COUNT is a Redis hint, not a page-size guarantee. Persist the unprocessed tail before advancing its cursor.
            int count=Math.min(traces.size(),properties.getBatchSize());
            for(int i=0;i<count;i++) {
                service.inspectReservation(voucher,traces.get(i));
                c.setPendingTraces(json.writeValueAsString(traces.subList(i+1,traces.size())));
            }
            if(count==traces.size()) {
                c.setPendingTraces(null);c.setRedisCursor(c.getPendingNextCursor());
                if("0".equals(c.getRedisCursor())) { c.setLastId(voucher);c.setResourceKey(""); }
            }
        } catch(RedisReservations.CorruptRedisStateException e) {
            if(voucher==0)throw e;
            service.inspectCorruptRedis(voucher,e);
            c.setLastId(voucher);c.setResourceKey("");c.setRedisCursor("0");c.setPendingTraces(null);c.setPendingNextCursor("0");
        } catch(java.io.IOException e) { throw new IllegalStateException("扫描进度无法解析",e); }
    }
    private static void cycle(ReconcileCursor c) { c.setCompletedCycles(c.getCompletedCycles()+1); }
}
