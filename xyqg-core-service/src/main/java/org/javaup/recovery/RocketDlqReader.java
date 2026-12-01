package org.javaup.recovery;

import jakarta.annotation.PreDestroy;
import org.apache.rocketmq.client.consumer.*;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.remoting.protocol.ResponseCode;
import org.javaup.seckill.CoreSeckillProperties;
import org.springframework.stereotype.Component;
import java.util.*;

/** Manual pull does not ACK, reset or change the original consumer group's offsets. */
@Component
@SuppressWarnings("deprecation")
public class RocketDlqReader implements DlqReader {
    private final RecoveryProperties props;
    private final CoreSeckillProperties core;
    private DefaultMQPullConsumer client;
    public RocketDlqReader(RecoveryProperties props,CoreSeckillProperties core){this.props=props;this.core=core;}
    private synchronized DefaultMQPullConsumer client() throws Exception {
        if(client==null){
            var created=new DefaultMQPullConsumer(props.getDlqReaderGroup());created.setNamesrvAddr(props.getNameserver());
            created.setInstanceName("archive-"+UUID.randomUUID());created.setConsumerPullTimeoutMillis(1500);created.setMqClientApiTimeout(2000);
            try{created.start();client=created;}catch(Exception e){created.shutdown();throw e;}
        }
        return client;
    }
    @Override public List<Queue> queues() throws Exception {
        var queues=new ArrayList<Queue>();
        for(String group:List.of(core.getConsumerGroup(),props.getReplayConsumerGroup())){
            try {
                var q=client().fetchSubscribeMessageQueues("%DLQ%"+group);
                q.stream().sorted(Comparator.comparing(MessageQueue::getBrokerName).thenComparingInt(MessageQueue::getQueueId))
                        .map(v->new Queue(v.getTopic(),v.getBrokerName(),v.getQueueId())).forEach(queues::add);
            }catch(MQClientException e){if(!missingTopic(e))throw e;}
        }
        return List.copyOf(queues);
    }
    private static boolean missingTopic(Throwable error){
        // MQAdminImpl wraps the broker response in a second MQClientException with code -1.
        for(int depth=0;error!=null && depth<8;depth++,error=error.getCause())
            if(error instanceof MQClientException client && client.getResponseCode()==ResponseCode.TOPIC_NOT_EXIST)return true;
        return false;
    }
    @Override public Page read(Queue queue,long offset,int limit) throws Exception {
        var q=new MessageQueue(queue.topic(),queue.broker(),queue.id());var c=client();long min=c.minOffset(q),max=c.maxOffset(q);
        boolean gap=offset<min || offset>max;long start=gap?min:offset;
        if(start==max)return new Page(max,List.of(),gap);
        var result=c.pull(q,"*",start,limit,1500);
        if(result.getPullStatus()==PullStatus.OFFSET_ILLEGAL)throw new IllegalStateException("死信偏移发生变化，保留检查点等待复查");
        var values=result.getMsgFoundList()==null?List.<Entry>of():result.getMsgFoundList().stream().map(m->new Entry(m.getBody(),m.getMsgId())).toList();
        return new Page(result.getNextBeginOffset(),values,gap);
    }
    @PreDestroy @Override public synchronized void close(){if(client!=null)client.shutdown();}
}
