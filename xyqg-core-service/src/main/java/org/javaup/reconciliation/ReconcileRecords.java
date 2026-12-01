package org.javaup.reconciliation;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.javaup.mapper.CoreReconciliationMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

@Repository
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class ReconcileRecords {
    private final CoreReconciliationMapper mapper;
    public ReconcileRecords(CoreReconciliationMapper mapper) { this.mapper=mapper; }
    public void observe(String type,long voucher,long order,long trace,Long user,String subject,String detail) {
        var row=new ReconcileIssue();
        row.setIssueKey(fingerprint(type+"|"+voucher+"|"+order+"|"+trace+"|"+subject));
        row.setIssueType(type);row.setVoucherId(voucher);row.setOrderId(order);row.setTraceId(trace);row.setUserId(user);
        row.setSubject(shorten(subject,128));row.setDetail(shorten(detail,512));mapper.observe(row);
    }
    public List<ReconcileIssue> due(int limit) {
        if(limit<1 || limit>100) throw new IllegalArgumentException("无效批次大小");
        return mapper.selectList(new QueryWrapper<ReconcileIssue>()
                .and(w->w.in("status","PENDING","RETRY","MANUAL").apply("next_attempt_at<=CURRENT_TIMESTAMP"))
                .or(w->w.eq("status","PROCESSING").apply("lease_until<=CURRENT_TIMESTAMP"))
                .orderByAsc("next_attempt_at","id").last("LIMIT "+limit));
    }
    public ReconcileIssue claim(long id,String token,int seconds) {
        if(mapper.claimIssue(id,token,seconds)!=1) return null;
        var row=mapper.selectById(id);
        return row!=null && token.equals(row.getLeaseToken()) && "PROCESSING".equals(row.getStatus())?row:null;
    }
    public void finish(ReconcileIssue row,String status,String detail) {
        int delay="MANUAL".equals(status)?60:"RETRY".equals(status)?Math.min(60,1<<Math.min(6,row.getAttempts())):0;
        mapper.finishIssue(row.getId(),row.getLeaseToken(),status,shorten(detail,512),delay);
    }
    private static String shorten(String text,int max) { return text==null?"":text.substring(0,Math.min(max,text.length())); }
    private static String fingerprint(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
