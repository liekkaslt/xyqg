package org.javaup.reconciliation;

import org.javaup.database.UserOrderIndexRow;
import org.javaup.database.CorePhysicalDatabase;
import org.javaup.database.SqlTableName;
import org.javaup.orders.CoreVoucherOrder;
import org.javaup.id.OrderIdTime;
import org.javaup.mapper.*;
import org.javaup.orders.OrderRouteGuard;
import org.javaup.seckill.*;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class CoreReconciliationService {
    private static final Logger log=LoggerFactory.getLogger(CoreReconciliationService.class);
    private final CoreOrderProcessMapper processes;
    private final CoreOrderMapper orders;
    private final CoreUserOrderIndexMapper indexes;
    private final CoreReconciliationMapper mapper;
    private final RedisReservations redis;
    private final ReconcileTransactions transactions;
    private final CoreOrderSettlement settlement;
    private final ReconcileRecords records;
    private final ReconciliationProperties properties;
    private final OrderRouteGuard routes;
    private final CorePhysicalDatabase physical;
    public CoreReconciliationService(CoreOrderProcessMapper processes,CoreOrderMapper orders,CoreUserOrderIndexMapper indexes,
            CoreReconciliationMapper mapper,RedisReservations redis,ReconcileTransactions transactions,
            CoreOrderSettlement settlement,ReconcileRecords records,ReconciliationProperties properties,OrderRouteGuard routes,CorePhysicalDatabase physical) {
        this.processes=processes;this.orders=orders;this.indexes=indexes;this.mapper=mapper;this.redis=redis;
        this.transactions=transactions;this.settlement=settlement;this.records=records;this.properties=properties;
        this.routes=routes;
        this.physical=physical;
    }
    public void inspectPhysicalOrder(CoreVoucherOrder row,String month) {
        if(row.getId()==null || row.getId()<=0 || !month.equals(OrderIdTime.suffix(OrderIdTime.month(row.getId())))) {
            records.observe("ORDER_ROUTE_CONFLICT",row.getVoucherId(),row.getId()==null?0:row.getId(),nvl(row.getTraceId()),
                    row.getUserId(),month,"正式订单所在物理月表与订单号月份冲突，保留原记录等待核对");return;
        }
        inspectOrder(row.getId());
    }
    public void inspectCorruptRedis(long voucher,RedisReservations.CorruptRedisStateException error) {
        records.observe("REDIS_KEY_INVALID",voucher,0,0,null,"","Redis 结构异常: "+error.role()+"，保留原数据等待人工核对");
    }
    public void inspectOrder(long id) {
        OrderProcess p=processes.selectById(id);
        if(p!=null && !validProcessStatus(p.getStatus())) {issue("PROCESS_STATE_INVALID",p,"处理流水状态不合法，停止自动修复");return;}
        if(!routes.registered(id)) {
            records.observe("UNROUTABLE_ORDER",p==null?0:p.getVoucherId(),id,p==null?0:p.getTraceId(),
                    p==null?null:p.getUserId(),"","订单所属月表未注册，停止自动处理并保留原记录");return;
        }
        var order=orders.selectById(id);
        if(p==null) {
            if(order!=null) records.observe("PROCESS_MISSING",order.getVoucherId(),id,nvl(order.getTraceId()),order.getUserId(),"","正式订单缺少处理流水");
            return;
        }
        if((order!=null && (!"CREATED".equals(p.getStatus()) || !ReconcileTransactions.matches(p,order)))) {
            issue("ORDER_CONFLICT",p,"处理流水与正式订单冲突");return;
        }
        if("CREATED".equals(p.getStatus())) {
            if(order==null) { issue("ORDER_MISSING",p,"成单流水缺少正式订单");return; }
            var index=indexes.findRow(p.getUserId(),id);
            if(index==null) issue("INDEX_MISSING",p,"正式订单缺少用户索引");
            else if(index.getVoucherId()!=p.getVoucherId() || !Objects.equals(index.getCreateTime(),order.getCreateTime()))
                issue("INDEX_CONFLICT",p,"用户索引与正式订单不一致");
        }
        RedisReservations.Snapshot snapshot;
        try { snapshot=redis.snapshot(p.getVoucherId(),p.getTraceId(),p.getUserId()); }
        catch(RedisReservations.CorruptReservationException e) { issue("REDIS_STATE",p,"Redis 预扣流水损坏");return; }
        Reservation r=snapshot.reservation();
        if("PENDING".equals(p.getStatus())) {
            if(r==null || !same(p,r) || !"RESERVED".equals(r.getStatus())) issue("REDIS_STATE",p,"待处理流水与 Redis 预扣不一致");
            else if(System.currentTimeMillis()>=p.getValidUntilMs()) issue("EXPIRED_RESERVATION",p,"预扣超时尚未收尾");
            else if(!snapshot.pending()) issue("PENDING_MISSING",p,"预扣缺少待恢复队列成员");
            return;
        }
        boolean created="CREATED".equals(p.getStatus());
        boolean healthy=r!=null && same(p,r) && (created?"CONFIRMED":"RELEASED").equals(r.getStatus())
                && (created?Long.toString(p.getTraceId()).equals(snapshot.claim()):!Long.toString(p.getTraceId()).equals(snapshot.claim()))
                && !snapshot.pending() && p.isRedisSynced();
        if(!healthy) issue("REDIS_STATE",p,"数据库终态与 Redis 确认或释放状态不一致");
        else if("WAITLIST".equals(r.getSource())) {
            try { redis.validateWaitlistTerminal(p); }
            catch(RedisReservations.CorruptReservationException e) {
                records.observe("WAITLIST_STATE_INVALID",p.getVoucherId(),p.getOrderId(),p.getTraceId(),p.getUserId(),"terminal",
                        "候补终态记录损坏或与原订单不一致，保留原记录等待核对");
            }
        }
    }
    public void inspectReservation(long voucher,String trace) {
        Reservation r;
        try { r=redis.get(Long.toString(voucher),trace);validate(voucher,trace,r); }
        catch(RedisReservations.CorruptReservationException|ReconciliationConflict e) {
            records.observe("RESERVATION_INVALID",voucher,0,positive(trace),null,trace,"预扣流水缺失、损坏或归属不符");return;
        }
        long id=Long.parseLong(r.getOrderId());OrderProcess p=processes.selectById(id);
        if(p!=null && !same(p,r)) {
            records.observe("RESERVATION_IDENTITY_CONFLICT",voucher,id,Long.parseLong(trace),p.getUserId(),trace,
                    "扫描到的预扣与数据库原流水归属不符，停止自动释放");return;
        }
        if(!routes.registered(id)) {
            records.observe("UNROUTABLE_ORDER",voucher,id,Long.parseLong(trace),p==null?null:p.getUserId(),trace,
                    "预扣订单所属月表未注册，保留原预扣等待核对");return;
        }
        if(p!=null) { inspectOrder(id);return; }
        if(orders.selectById(id)!=null || !"RESERVED".equals(r.getStatus())) {
            records.observe("PROCESS_MISSING",voucher,id,Long.parseLong(trace),Long.parseLong(r.getUserId()),"","预扣流水缺少对应处理记录");
        } else if(System.currentTimeMillis()>=r.getValidUntilMs()) {
            records.observe("EXPIRED_RESERVATION",voucher,id,Long.parseLong(trace),Long.parseLong(r.getUserId()),"","未落库预扣已超时");
        } else if(!redis.snapshot(voucher,Long.parseLong(trace),Long.parseLong(r.getUserId())).pending()) {
            records.observe("PENDING_MISSING",voucher,id,Long.parseLong(trace),Long.parseLong(r.getUserId()),"","有效预扣缺少待恢复队列成员");
        }
    }
    public void inspectIndex(UserOrderIndexRow row) {
        if(!routes.registered(row.getOrderId())) {
            records.observe("UNROUTABLE_ORDER",row.getVoucherId(),row.getOrderId(),0,null,Long.toString(row.getUserId()),
                    "索引订单所属月表未注册，保留原索引等待核对");return;
        }
        var order=orders.selectById(row.getOrderId());
        if(order==null || order.getUserId()!=row.getUserId() || order.getVoucherId()!=row.getVoucherId()
                || !Objects.equals(order.getCreateTime(),row.getCreateTime())) {
            records.observe("INDEX_ORPHAN",row.getVoucherId(),row.getOrderId(),0,null,Long.toString(row.getUserId()),"用户索引没有匹配的正式订单，保留原记录等待核对");
        }
    }
    public void inspectStock(long voucher) {
        var row=mapper.stock(voucher);if(row==null) return;
        redis.validateSchema(voucher,false);
        String value=redis.stockValue(voucher);
        if(value==null && row.getCoreRedisInitialized()!=0)
            records.observe("STOCK_MISSING",voucher,0,0,null,"","已初始化活动的 Redis 库存键丢失，等待核对");
        else if(value!=null && !validStock(value))
            records.observe("STOCK_INVALID",voucher,0,0,null,"","Redis 库存值无效，等待核对");
    }
    public void work() {
        for(var candidate:records.due(properties.getBatchSize())) {
            var row=records.claim(candidate.getId(),UUID.randomUUID().toString(),properties.getLeaseSeconds());
            if(row==null) continue;
            try { repair(row);records.finish(row,"RESOLVED","已按当前权威状态核对并完成幂等处理"); }
            catch(ReconciliationConflict|RedisReservations.CorruptReservationException e) { records.finish(row,"MANUAL",e.getMessage()); }
            catch(Exception e) {
                log.warn("CORE_RECONCILE_RETRY issueId={} orderId={}",row.getId(),row.getOrderId(),e);
                records.finish(row,"RETRY","中间件或数据库暂不可用，稍后重试");
            }
        }
    }
    private void repair(ReconcileIssue row) {
        if("REDIS_KEY_INVALID".equals(row.getIssueType())) { redis.validateSchema(row.getVoucherId(),false);return; }
        if("WAITLIST_STATE_INVALID".equals(row.getIssueType())) {
            if("terminal".equals(row.getSubject())) {
                var p=processes.selectById(row.getOrderId());
                if(p==null || p.getVoucherId()!=row.getVoucherId() || p.getTraceId()!=row.getTraceId()
                        || !Objects.equals(p.getUserId(),row.getUserId())
                        || !("CREATED".equals(p.getStatus()) || "CANCELED".equals(p.getStatus())))
                    throw new ReconciliationConflict("候补异常与数据库原终态不一致");
                redis.validateWaitlistTerminal(p);
            } else redis.validateSchema(row.getVoucherId(),true);
            return;
        }
        if("ORDER_ROUTE_CONFLICT".equals(row.getIssueType())) {
            if(!row.getSubject().matches("\\d{4}(0[1-9]|1[0-2])"))throw new ReconciliationConflict("物理月份记录不合法");
            var actual=physical.mapper().findOrder(new SqlTableName("tb_voucher_order_"+row.getSubject()),row.getOrderId());
            if(actual!=null && !row.getSubject().equals(OrderIdTime.suffix(OrderIdTime.month(actual.getId()))))
                throw new ReconciliationConflict("错月订单仍存在，需核对原物理记录，禁止自动搬移或删除");
            return;
        }
        if(row.getIssueType().startsWith("STOCK_")) {
            var stock=mapper.stock(row.getVoucherId());String value=redis.stockValue(row.getVoucherId());
            if(stock==null) throw new ReconciliationConflict("数据库库存记录缺失，等待人工核对");
            if(stock!=null && ((value==null && stock.getCoreRedisInitialized()!=0) || (value!=null && !validStock(value))))
                throw new ReconciliationConflict("库存信息不完整，保持停止受理；需人工核对后恢复");
            return;
        }
        if(row.getOrderId()!=0 && !routes.registered(row.getOrderId()))
            throw new ReconciliationConflict("订单所属月表未注册，需核对原始订单号与月表目录后恢复");
        if("RESERVATION_IDENTITY_CONFLICT".equals(row.getIssueType())) {
            Reservation scanned=redis.get(Long.toString(row.getVoucherId()),row.getSubject());
            validate(row.getVoucherId(),row.getSubject(),scanned);
            OrderProcess original=processes.selectById(row.getOrderId());
            if(original==null || !same(original,scanned))
                throw new ReconciliationConflict("扫描预扣与数据库原流水仍不一致，禁止自动确认、释放或覆盖");
        }
        if("INDEX_ORPHAN".equals(row.getIssueType())) {
            var index=indexes.findRow(Long.parseLong(row.getSubject()),row.getOrderId());
            if(index!=null) {
                var order=orders.selectById(row.getOrderId());
                if(order==null || order.getUserId()!=index.getUserId() || order.getVoucherId()!=index.getVoucherId()
                        || !Objects.equals(order.getCreateTime(),index.getCreateTime()))
                    throw new ReconciliationConflict("索引与正式订单冲突，保留原记录等待人工核对");
            }
            return;
        }
        if("RESERVATION_INVALID".equals(row.getIssueType())) {
            Reservation r=redis.get(Long.toString(row.getVoucherId()),row.getSubject());
            validate(row.getVoucherId(),row.getSubject(),r);
            inspectReservation(row.getVoucherId(),row.getSubject());return;
        }
        OrderProcess p=processes.selectById(row.getOrderId());
        if(p!=null && !validProcessStatus(p.getStatus()))
            throw new ReconciliationConflict("处理流水状态不合法");
        if(p!=null && (p.getVoucherId()!=row.getVoucherId() || (row.getTraceId()!=0 && p.getTraceId()!=row.getTraceId())))
            throw new ReconciliationConflict("对账记录与当前订单归属冲突");
        if(p!=null) {
            p=transactions.verifyAndRepairIndex(row.getOrderId());
            if(!"PENDING".equals(p.getStatus())) { settle(p);return; }
        } else if(orders.selectById(row.getOrderId())!=null) {
            throw new ReconciliationConflict("正式订单缺少处理流水，停止自动修复");
        }
        Reservation r=redis.get(Long.toString(row.getVoucherId()),Long.toString(row.getTraceId()));
        validate(row.getVoucherId(),Long.toString(row.getTraceId()),r);
        if(!Long.toString(row.getOrderId()).equals(r.getOrderId()) || (p!=null && !same(p,r)))
            throw new ReconciliationConflict("原订单与预扣流水不匹配");
        if(!"RESERVED".equals(r.getStatus())) throw new ReconciliationConflict("预扣终态缺少匹配的数据库终态");
        if(System.currentTimeMillis()>=r.getValidUntilMs()) {
            p=transactions.cancelExpired(r);
            if(!"PENDING".equals(p.getStatus())) { settle(p);return; }
        }
        String result=redis.restorePending(r);
        if(!"DONE".equals(result) && !"TERMINAL".equals(result)) throw new ReconciliationConflict("恢复队列重建被拒绝: "+result);
    }
    private void settle(OrderProcess p) {
        String result=settlement.synchronizeResult(p);
        if("DONE".equals(result)) return;
        if(Set.of("MISSING","CONFLICT","STOCK_MISSING","STOCK_INVALID").contains(result))
            throw new ReconciliationConflict("原预扣无法安全结算: "+result);
        throw new IllegalStateException("结算等待重试");
    }
    private void issue(String type,OrderProcess p,String detail) {
        records.observe(type,p.getVoucherId(),p.getOrderId(),p.getTraceId(),p.getUserId(),"",detail);
    }
    private static boolean same(OrderProcess p,Reservation r) {
        return Long.toString(p.getOrderId()).equals(r.getOrderId()) && Long.toString(p.getTraceId()).equals(r.getTraceId())
                && Long.toString(p.getUserId()).equals(r.getUserId()) && Long.toString(p.getVoucherId()).equals(r.getVoucherId())
                && r.getQuantity()==1 && p.getReservedAtMs()==r.getReservedAtMs() && p.getValidUntilMs()==r.getValidUntilMs();
    }
    private static void validate(long voucher,String trace,Reservation r) {
        if(r==null || positive(trace)==0 || !trace.equals(r.getTraceId()) || !Long.toString(voucher).equals(r.getVoucherId())
                || positive(r.getUserId())==0 || positive(r.getOrderId())==0 || r.getQuantity()!=1
                || r.getValidUntilMs()<r.getReservedAtMs() || r.getStatus()==null || !Set.of("RESERVED","CONFIRMED","RELEASED").contains(r.getStatus()))
            throw new ReconciliationConflict("预扣流水缺失或归属、状态不合法");
        try { OrderIdTime.month(Long.parseLong(r.getOrderId())); }
        catch(RuntimeException e) { throw new ReconciliationConflict("预扣订单号无法路由"); }
    }
    private static long positive(String value) { try { long n=Long.parseLong(value);return n>0?n:0; } catch(Exception e) { return 0; } }
    private static long nvl(Long value) { return value==null?0:value; }
    private static boolean validProcessStatus(String value) { return value!=null && Set.of("PENDING","CREATED","CANCELED").contains(value); }
    private static boolean validStock(String value) { try { long n=Long.parseLong(value);return n>=0 && n<=Integer.MAX_VALUE && Long.toString(n).equals(value); } catch(Exception e) { return false; } }
}
