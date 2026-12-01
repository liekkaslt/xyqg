package org.javaup.recovery;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.micrometer.core.instrument.*;
import io.micrometer.core.instrument.Timer;
import org.javaup.activity.ActivityCacheProperties;
import org.javaup.dto.Result;
import org.javaup.mapper.*;
import org.javaup.utils.UserHolder;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/recovery")
public class RecoveryController {
    private static final Set<String> POOL_METRICS=Set.of("hikaricp.connections.acquire","hikaricp.connections.timeout",
            "hikaricp.connections.active","hikaricp.connections.pending");
    public record FailureView(String id,String orderId,String traceId,String userId,String voucherId,String messageId,boolean inDlq,
                              boolean malformed,boolean payloadConflict,String lastError,int observations,LocalDateTime firstSeenAt,LocalDateTime lastSeenAt) { }
    public record TaskView(String id,String failureId,String orderId,String status,boolean paused,int attempts,String deliveryStatus,
                           String messageId,String result,LocalDateTime nextRunAt,LocalDateTime createdAt,LocalDateTime updatedAt) { }
    public record Page<T>(List<T> items,String nextCursor,boolean hasMore) { }
    public record Selection(List<Long> failureIds) { }
    public record Pause(Boolean paused) { }
    public record Preview(String failureId,String code,String reason,String taskId) { }
    public record Metric(String name,Map<String,String> tags,double count,double totalMillis,double maxMillis) { }
    private final ActivityCacheProperties access;
    private final CoreMessageFailureMapper failures;
    private final CoreReplayTaskMapper tasks;
    private final ReplayInspector inspector;
    private final ReplayRequests requests;
    private final RecoveryProperties props;
    private final MeterRegistry metrics;
    public RecoveryController(ActivityCacheProperties access,CoreMessageFailureMapper failures,CoreReplayTaskMapper tasks,ReplayInspector inspector,ReplayRequests requests,RecoveryProperties props,MeterRegistry metrics){
        this.access=access;this.failures=failures;this.tasks=tasks;this.inspector=inspector;this.requests=requests;this.props=props;this.metrics=metrics;
    }
    private long actor(){
        var user=UserHolder.getUser();if(user==null)throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"请先登录");
        if(!access.getManagerUserIds().contains(user.getId()))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"当前账号没有链路运维权限");return user.getId();
    }
    @GetMapping("/permissions") public Result<Map<String,Object>> permissions(){
        var user=UserHolder.getUser();if(user==null)throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"请先登录");
        return Result.ok(Map.of("canManage",access.getManagerUserIds().contains(user.getId()),"enabled",props.isEnabled()));
    }
    @GetMapping("/overview") public Result<Map<String,Object>> overview(){
        actor();var values=new ArrayList<Metric>();
        for(Meter meter:metrics.getMeters()){
            if(!meter.getId().getName().startsWith("seckill.core.") && !POOL_METRICS.contains(meter.getId().getName()))continue;
            var tags=new TreeMap<String,String>();meter.getId().getTags().forEach(t->tags.put(t.getKey(),t.getValue()));
            if(meter instanceof Counter c)values.add(new Metric(meter.getId().getName(),tags,c.count(),0,0));
            else if(meter instanceof Timer t)values.add(new Metric(meter.getId().getName(),tags,t.count(),t.totalTime(TimeUnit.MILLISECONDS),t.max(TimeUnit.MILLISECONDS)));
            else if(meter instanceof Gauge g && Double.isFinite(g.value()))values.add(new Metric(meter.getId().getName(),tags,g.value(),0,0));
        }
        values.sort(Comparator.comparing(Metric::name).thenComparing(v->v.tags().toString()));
        return Result.ok(Map.of("metrics",values,"enabled",props.isEnabled(),"sharedQps",props.getSharedQps(),"maxAttempts",props.getMaxAttempts(),"instanceOnly",true));
    }
    @GetMapping("/failures") public Result<Page<FailureView>> failures(@RequestParam(name="before",required=false) Long before,@RequestParam(name="limit",defaultValue="20") int limit,
            @RequestParam(name="voucherId",required=false) Long voucherId,@RequestParam(name="orderId",required=false) Long orderId,@RequestParam(name="dlqOnly",defaultValue="false") boolean dlqOnly){
        actor();pageArgs(before,limit);positive(voucherId);positive(orderId);
        var q=new QueryWrapper<MessageFailure>().lt(before!=null,"id",before).eq(voucherId!=null,"voucher_id",voucherId)
                .eq(orderId!=null,"order_id",orderId).eq(dlqOnly,"in_dlq",1).orderByDesc("id").last("LIMIT "+(limit+1));
        var rows=failures.selectList(q);boolean more=rows.size()>limit;var selected=rows.subList(0,Math.min(rows.size(),limit));
        return Result.ok(new Page<>(selected.stream().map(f->new FailureView(str(f.getId()),str(f.getOrderId()),str(f.getTraceId()),str(f.getUserId()),str(f.getVoucherId()),
                f.getMessageId(),f.isInDlq(),f.isMalformed(),f.isPayloadConflict(),f.getLastError(),f.getObservations(),f.getFirstSeenAt(),f.getLastSeenAt())).toList(),
                more?str(selected.get(selected.size()-1).getId()):null,more));
    }
    @PostMapping("/preview") public Result<List<Preview>> preview(@RequestBody Selection selection){
        actor();var ids=selection(selection);var values=new ArrayList<Preview>();
        for(long id:ids){var verdict=inspector.inspect(failures.selectById(id));var task=tasks.byFailure(id);
            values.add(new Preview(Long.toString(id),verdict.code(),verdict.reason(),task==null?null:str(task.getId())));}
        return Result.ok(values);
    }
    @PostMapping("/replays") public Result<List<ReplayRequests.Requested>> create(@RequestBody Selection selection){long user=actor();return Result.ok(requests.create(selection(selection),user));}
    @GetMapping("/replays") public Result<Page<TaskView>> tasks(@RequestParam(name="before",required=false) Long before,@RequestParam(name="limit",defaultValue="20") int limit,@RequestParam(name="status",required=false) String status){
        actor();pageArgs(before,limit);
        if(status!=null && !Set.of("WAITING","RETRY","VERIFYING","SUCCEEDED","SKIPPED","MANUAL").contains(status))throw new IllegalArgumentException("任务状态不合法");
        var rows=tasks.selectList(new QueryWrapper<ReplayTask>().lt(before!=null,"id",before).eq(status!=null,"status",status).orderByDesc("id").last("LIMIT "+(limit+1)));
        boolean more=rows.size()>limit;var page=rows.subList(0,Math.min(rows.size(),limit));
        return Result.ok(new Page<>(page.stream().map(t->new TaskView(str(t.getId()),str(t.getFailureId()),str(t.getOrderId()),t.getStatus(),t.isPaused(),t.getAttempts(),
                t.getDeliveryStatus(),t.getMessageId(),t.getResult(),t.getNextRunAt(),t.getCreatedAt(),t.getUpdatedAt())).toList(),more?str(page.get(page.size()-1).getId()):null,more));
    }
    @PostMapping("/replays/{id}/pause") public Result<Void> pause(@PathVariable("id") long id,@RequestBody Pause body){
        long user=actor();if(body==null || body.paused()==null)throw new IllegalArgumentException("请选择暂停或继续");requests.pause(id,body.paused(),user);return Result.ok(null);
    }
    private List<Long> selection(Selection s){if(s==null || s.failureIds()==null || s.failureIds().isEmpty() || s.failureIds().size()>20 || s.failureIds().stream().anyMatch(v->v==null || v<=0))throw new IllegalArgumentException("每次请选择 1 至 20 条失败记录");return new ArrayList<>(new TreeSet<>(s.failureIds()));}
    private void pageArgs(Long before,int limit){if(limit<1 || limit>50 || (before!=null && before<=0))throw new IllegalArgumentException("无效的分页参数");}
    private void positive(Long id){if(id!=null && id<=0)throw new IllegalArgumentException("标识必须为正数");}
    private static String str(Long value){return value==null?null:value.toString();}
    @ExceptionHandler(ResponseStatusException.class) public ResponseEntity<Result<String>> rejected(ResponseStatusException e){return ResponseEntity.status(e.getStatusCode()).body(Result.fail(e.getReason()));}
    @ExceptionHandler({IllegalArgumentException.class,IllegalStateException.class}) public ResponseEntity<Result<String>> invalid(RuntimeException e){return ResponseEntity.badRequest().body(Result.fail(e.getMessage()));}
}
