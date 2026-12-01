package org.javaup.orders;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.javaup.entity.Voucher;
import org.javaup.exception.XyqgFrameException;
import org.javaup.id.OrderIdTime;
import org.javaup.mapper.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class MyOrderQueryService {
    private final CoreUserOrderIndexMapper index;
    private final CoreOrderMapper orders;
    private final VoucherMapper vouchers;
    public MyOrderQueryService(CoreUserOrderIndexMapper index,CoreOrderMapper orders,VoucherMapper vouchers) {
        this.index=index;this.orders=orders;this.vouchers=vouchers;
    }
    public record OrderView(String orderId,String voucherId,String shopId,String title,String subTitle,
                            Long payValue,Long actualValue,LocalDateTime createTime,String status) { }
    public record OrderPage(List<OrderView> items,String nextCursor,boolean hasMore) { }
    public OrderPage page(long userId,Long before,int limit,LocalDateTime from,LocalDateTime to) {
        if(limit<1 || limit>50) throw new XyqgFrameException("每页数量必须为 1～50");
        if(before!=null && before<=0) throw new XyqgFrameException("无效的分页游标");
        if((from==null)!=(to==null)) throw new XyqgFrameException("请同时填写起止时间");
        Long low=null,high=null;
        if(from!=null) {
            if(!from.isBefore(to)) throw new XyqgFrameException("结束时间必须晚于开始时间");
            try { low=OrderIdTime.lowerBound(from.atZone(OrderIdTime.ZONE).toInstant());
                  high=OrderIdTime.lowerBound(to.atZone(OrderIdTime.ZONE).toInstant()); }
            catch(IllegalArgumentException e) { throw new XyqgFrameException(e.getMessage()); }
            if(high<=low) return new OrderPage(List.of(),null,false);
        }
        List<Long> selected=index.pageIds(userId,before,low,high,limit+1);
        boolean hasMore=selected.size()>limit;
        List<Long> ids=selected.subList(0,Math.min(limit,selected.size()));
        if(ids.isEmpty()) return new OrderPage(List.of(),null,false);
        Map<String,OrderView> found=views(userId,ids).stream().collect(Collectors.toMap(OrderView::orderId,Function.identity()));
        List<OrderView> ordered=ids.stream().map(id -> {
            OrderView value=found.get(Long.toString(id));
            if(value==null) throw new IllegalStateException("用户订单索引指向缺失或归属不符的订单: "+id);
            return value;
        }).toList();
        return new OrderPage(ordered,hasMore?Long.toString(ids.get(ids.size()-1)):null,hasMore);
    }
    public OrderView detail(long userId,long orderId) {
        if(orderId<=0 || index.countForUserOrder(userId,orderId)==0) throw new XyqgFrameException("没有找到该订单");
        return views(userId,List.of(orderId)).stream().findFirst().orElseThrow(()->new XyqgFrameException("没有找到该订单"));
    }
    private List<OrderView> views(long userId,List<Long> ids) {
        List<CoreVoucherOrder> rows=orders.selectList(new LambdaQueryWrapper<CoreVoucherOrder>()
                .select(CoreVoucherOrder::getId,CoreVoucherOrder::getVoucherId,CoreVoucherOrder::getCreateTime,CoreVoucherOrder::getStatus)
                .in(CoreVoucherOrder::getId,ids).eq(CoreVoucherOrder::getUserId,userId));
        if(rows.isEmpty()) return List.of();
        List<Long> voucherIds=rows.stream().map(CoreVoucherOrder::getVoucherId).distinct().toList();
        Map<Long,Voucher> info=vouchers.selectList(new LambdaQueryWrapper<Voucher>()
                .select(Voucher::getId,Voucher::getShopId,Voucher::getTitle,Voucher::getSubTitle,Voucher::getPayValue,Voucher::getActualValue)
                .in(Voucher::getId,voucherIds)).stream().collect(Collectors.toMap(Voucher::getId,Function.identity()));
        return rows.stream().map(row -> {
            Voucher v=info.get(row.getVoucherId());
            return new OrderView(Long.toString(row.getId()),Long.toString(row.getVoucherId()),
                    v==null?null:Long.toString(v.getShopId()),v==null?"优惠券信息暂不可用":v.getTitle(),
                    v==null?null:v.getSubTitle(),v==null?null:v.getPayValue(),v==null?null:v.getActualValue(),
                    row.getCreateTime(),row.getStatus()==1?"CREATED":"CANCELED");
        }).toList();
    }
}
