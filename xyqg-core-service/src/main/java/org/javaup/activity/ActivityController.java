package org.javaup.activity;

import jakarta.validation.Valid;
import org.javaup.dto.Result;
import org.javaup.utils.UserHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@RestController
@ConditionalOnProperty(name="seckill.core.enabled", havingValue="true")
public class ActivityController {
    private final ActivityQueryService query;
    private final ActivityWriteService writes;
    private final ActivityCacheProperties props;
    private final ActivityInventoryQueryService inventory;
    public ActivityController(ActivityQueryService query,ActivityWriteService writes,ActivityCacheProperties props,
            ActivityInventoryQueryService inventory){
        this.query=query;this.writes=writes;this.props=props;this.inventory=inventory;
    }
    @GetMapping("/voucher/{voucherId}/detail")
    public Result<ActivityDetail> detail(@PathVariable("voucherId") long id){return Result.ok(query.get(id));}
    @GetMapping("/voucher/{voucherId}/stock")
    public Result<ActivityInventory> stock(@PathVariable("voucherId") long id){return Result.ok(inventory.get(id));}
    private void manager(){
        var user=UserHolder.getUser();
        if(user==null || !props.getManagerUserIds().contains(user.getId()))
            throw new ActivityQueryException("当前账号没有活动维护权限");
    }
    @PostMapping("/activity-admin")
    public Result<Long> publish(@Valid @RequestBody ActivityWriteService.Publish p){manager();return Result.ok(writes.publish(p));}
    @PutMapping("/activity-admin/{voucherId}")
    public Result<Long> edit(@PathVariable("voucherId") long id,@Valid @RequestBody ActivityWriteService.Edit p){manager();return Result.ok(writes.edit(id,p));}
}
