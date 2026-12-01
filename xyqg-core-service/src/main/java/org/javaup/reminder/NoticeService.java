package org.javaup.reminder;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.javaup.exception.XyqgFrameException;
import org.javaup.mapper.ActivityNoticeMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import java.util.*;

@Service
public class NoticeService {
    private final ActivityNoticeMapper mapper;
    private final NoticeSignal signal;
    public NoticeService(ActivityNoticeMapper mapper,NoticeSignal signal){this.mapper=mapper;this.signal=signal;}
    public record Summary(long unread,String latestSequence) { }
    public record Page(List<ActivityNotice> items,String nextCursor,boolean hasMore) { }
    @Transactional(readOnly=true)
    public Summary summary(long user) {
        long unread=mapper.selectCount(new LambdaQueryWrapper<ActivityNotice>().eq(ActivityNotice::getUserId,user).eq(ActivityNotice::isRead,false));
        var latest=mapper.selectList(new LambdaQueryWrapper<ActivityNotice>().eq(ActivityNotice::getUserId,user).select(ActivityNotice::getSequence).orderByDesc(ActivityNotice::getSequence).last("LIMIT 1"));
        return new Summary(unread,latest.isEmpty()?"0":Long.toString(latest.get(0).getSequence()));
    }
    public Page page(long user,Long before,Long after,int limit) {
        if(limit<1 || limit>50 || (before!=null && before<=0) || (after!=null && after<0) || (before!=null && after!=null))throw new XyqgFrameException("无效消息分页参数");
        var q=new LambdaQueryWrapper<ActivityNotice>().eq(ActivityNotice::getUserId,user);
        if(before!=null)q.lt(ActivityNotice::getId,before);
        if(after!=null)q.gt(ActivityNotice::getSequence,after).orderByAsc(ActivityNotice::getSequence);else q.orderByDesc(ActivityNotice::getId);
        var rows=mapper.selectList(q.last("LIMIT "+(limit+1)));boolean more=rows.size()>limit;
        var items=List.copyOf(rows.subList(0,Math.min(limit,rows.size())));
        return new Page(items,items.isEmpty()?null:Long.toString(after==null?items.get(items.size()-1).getId():items.get(items.size()-1).getSequence()),more);
    }
    @Transactional(rollbackFor=Exception.class)
    public void read(long user,long id) {
        int n=mapper.update(null,new LambdaUpdateWrapper<ActivityNotice>().eq(ActivityNotice::getUserId,user).eq(ActivityNotice::getId,id)
                .eq(ActivityNotice::isRead,false).set(ActivityNotice::isRead,true));
        if(n==0 && mapper.selectCount(new LambdaQueryWrapper<ActivityNotice>().eq(ActivityNotice::getUserId,user).eq(ActivityNotice::getId,id))==0)
            throw new XyqgFrameException("消息不存在");
        if(n>0)TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCommit(){signal.changed(List.of(user),"read:"+id);}
        });
    }
}
