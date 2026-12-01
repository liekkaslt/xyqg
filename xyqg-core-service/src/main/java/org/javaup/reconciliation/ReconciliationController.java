package org.javaup.reconciliation;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.javaup.activity.ActivityCacheProperties;
import org.javaup.dto.Result;
import org.javaup.exception.XyqgFrameException;
import org.javaup.mapper.*;
import org.javaup.utils.UserHolder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDateTime;
import java.util.*;

@RestController
@RequestMapping("/reconciliation")
@ConditionalOnProperty(name="seckill.core.enabled",havingValue="true")
public class ReconciliationController {
    @ExceptionHandler(ResponseStatusException.class)
    public org.springframework.http.ResponseEntity<Result<String>> rejected(ResponseStatusException e) {
        return org.springframework.http.ResponseEntity.status(e.getStatusCode()).body(Result.fail(e.getReason()==null?"请先登录":e.getReason()));
    }
    private final CoreReconciliationMapper issues;
    private final CoreReconcileCursorMapper cursors;
    private final ActivityCacheProperties access;
    private final ReconciliationProperties properties;
    public ReconciliationController(CoreReconciliationMapper issues,CoreReconcileCursorMapper cursors,
                                    ActivityCacheProperties access,ReconciliationProperties properties) {
        this.issues=issues;this.cursors=cursors;this.access=access;this.properties=properties;
    }
    public record IssueView(String id,String voucherId,String orderId,String traceId,String issueType,String status,
                            String detail,int attempts,LocalDateTime firstSeenAt,LocalDateTime updatedAt,LocalDateTime nextAttemptAt) { }
    public record ProgressView(String scan,String resource,String lastId,long cycles,LocalDateTime updatedAt,String lastError) { }
    public record Report(List<IssueView> items,String nextCursor,boolean hasMore,boolean canViewAll,boolean enabled,
                         List<ProgressView> progress) { }
    @GetMapping
    public Result<Report> list(@RequestParam(name="before",required=false) Long before,
            @RequestParam(name="limit",defaultValue="20") int limit,@RequestParam(name="all",defaultValue="false") boolean all,
            @RequestParam(name="status",required=false) String status,@RequestParam(name="voucherId",required=false) Long voucherId) {
        var user=UserHolder.getUser();
        if(user==null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        boolean manager=access.getManagerUserIds().contains(user.getId());
        if(all && !manager) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"当前账号没有全局对账查看权限");
        if(limit<1 || limit>50 || (before!=null && before<=0) || (voucherId!=null && voucherId<=0))
            throw new XyqgFrameException("无效的分页或活动参数");
        if(status!=null && !Set.of("PENDING","PROCESSING","RETRY","RESOLVED","MANUAL").contains(status))
            throw new XyqgFrameException("无效的对账状态");
        var query=new QueryWrapper<ReconcileIssue>().eq(!all,"user_id",user.getId()).eq(status!=null,"status",status)
                .eq(voucherId!=null,"voucher_id",voucherId).lt(before!=null,"id",before).orderByDesc("id").last("LIMIT "+(limit+1));
        var selected=issues.selectList(query);boolean more=selected.size()>limit;
        var page=selected.subList(0,Math.min(limit,selected.size()));
        var views=page.stream().map(row->new IssueView(row.getId().toString(),row.getVoucherId().toString(),
                id(row.getOrderId()),id(row.getTraceId()),row.getIssueType(),row.getStatus(),row.getDetail(),row.getAttempts(),
                row.getFirstSeenAt(),row.getUpdatedAt(),row.getNextAttemptAt())).toList();
        var progress=all?cursors.selectList(new QueryWrapper<ReconcileCursor>().orderByAsc("scan_key")).stream()
                .map(c->new ProgressView(c.getScanKey(),c.getResourceKey(),c.getLastId().toString(),c.getCompletedCycles(),c.getUpdatedAt(),c.getLastError())).toList():List.<ProgressView>of();
        return Result.ok(new Report(views,more?page.get(page.size()-1).getId().toString():null,more,manager,properties.isEnabled(),progress));
    }
    private static String id(Long value) { return value==null || value==0?null:value.toString(); }
}
