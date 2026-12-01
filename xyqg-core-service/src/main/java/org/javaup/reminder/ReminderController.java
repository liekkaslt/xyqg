package org.javaup.reminder;

import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import org.javaup.activity.ActivityCacheProperties;
import org.javaup.dto.Result;
import org.javaup.execute.RateLimitHandler;
import org.javaup.mapper.ReminderMapper;
import org.javaup.ratelimit.extension.RateLimitScene;
import org.javaup.utils.UserHolder;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
public class ReminderController {
    private final ReminderTransactions tx;
    private final ReminderMapper mapper;
    private final ReminderProperties props;
    private final ActivityCacheProperties managers;
    private final RateLimitHandler limits;
    private final NoticeService notices;
    private final NoticeHub hub;
    public ReminderController(ReminderTransactions tx,ReminderMapper mapper,ReminderProperties props,ActivityCacheProperties managers,
            RateLimitHandler limits,NoticeService notices,NoticeHub hub){this.tx=tx;this.mapper=mapper;this.props=props;this.managers=managers;this.limits=limits;this.notices=notices;this.hub=hub;}
    private long user(){var u=UserHolder.getUser();if(u==null)throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);return u.getId();}
    private void manager(){if(!managers.getManagerUserIds().contains(user()))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"当前账号没有活动维护权限");}
    public record Subscription(SalePlan plan,boolean subscribed,boolean canChange,boolean enabled,boolean canManage) { }
    @GetMapping("/reminders/{voucherId}") public Result<Subscription> current(@PathVariable("voucherId") long voucherId){
        long user=user();var p=mapper.plan(voucherId);if(p==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"活动不存在");
        return Result.ok(new Subscription(p,mapper.subscribed(voucherId,user),p.upcoming(),props.isEnabled(),managers.getManagerUserIds().contains(user)));
    }
    @PostMapping("/reminders/{voucherId}") public Result<Subscription> subscribe(@PathVariable("voucherId") long voucherId){long u=user();limits.execute(voucherId,u,RateLimitScene.REMINDER_SUBSCRIBE);tx.subscription(voucherId,u,true);return current(voucherId);}
    @DeleteMapping("/reminders/{voucherId}") public Result<Subscription> cancel(@PathVariable("voucherId") long voucherId){long u=user();limits.execute(voucherId,u,RateLimitScene.REMINDER_SUBSCRIBE);tx.subscription(voucherId,u,false);return current(voucherId);}
    @GetMapping("/activity-admin/permissions") public Result<Boolean> permissions(){return Result.ok(managers.getManagerUserIds().contains(user()));}
    @GetMapping("/activity-admin/{voucherId}/sale-plan") public Result<SalePlan> plan(@PathVariable("voucherId") long voucherId){manager();var p=mapper.plan(voucherId);if(p==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND);return Result.ok(p);}
    @PutMapping("/activity-admin/{voucherId}/sale-plan") public Result<SalePlan> reschedule(@PathVariable("voucherId") long voucherId,@Valid @RequestBody ReminderTransactions.Change body){manager();return Result.ok(tx.reschedule(voucherId,body));}
    @GetMapping("/notices/summary") public Result<NoticeService.Summary> summary(){return Result.ok(notices.summary(user()));}
    @GetMapping("/notices") public Result<NoticeService.Page> list(@RequestParam(value="before",required=false) Long before,@RequestParam(value="after",required=false) Long after,@RequestParam(value="limit",defaultValue="20") int limit){return Result.ok(notices.page(user(),before,after,limit));}
    @PostMapping("/notices/{id}/read") public Result<Boolean> read(@PathVariable("id") long id){notices.read(user(),id);return Result.ok(true);}
    @GetMapping(value="/notices/stream",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(HttpServletRequest request,HttpServletResponse response){
        response.setHeader("Cache-Control","no-cache, no-transform");response.setHeader("X-Accel-Buffering","no");
        return hub.open(user(),request.getHeader("Authorization"));
    }
}
