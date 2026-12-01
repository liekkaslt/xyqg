package org.javaup.recovery;

import org.apache.rocketmq.client.consumer.DefaultMQPullConsumer;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.remoting.protocol.ResponseCode;
import org.javaup.seckill.CoreSeckillProperties;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import java.io.IOException;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SuppressWarnings("deprecation")
class RocketDlqReaderTest {
    DefaultMQPullConsumer client;
    RocketDlqReader reader;
    CoreSeckillProperties core;
    RecoveryProperties props;
    @BeforeEach void init(){
        client=mock(DefaultMQPullConsumer.class);core=new CoreSeckillProperties();props=new RecoveryProperties();reader=new RocketDlqReader(props,core);ReflectionTestUtils.setField(reader,"client",client);
    }
    MQClientException missing(){return new MQClientException("Can not find Message Queue",new MQClientException(ResponseCode.TOPIC_NOT_EXIST,"No DLQ has been created"));}
    @Test void nonexistentReplayDlqDoesNotHideAnExistingOrderDlq() throws Exception {
        when(client.fetchSubscribeMessageQueues("%DLQ%"+core.getConsumerGroup())).thenReturn(Set.of(new MessageQueue("%DLQ%"+core.getConsumerGroup(),"broker",0)));
        when(client.fetchSubscribeMessageQueues("%DLQ%"+props.getReplayConsumerGroup())).thenThrow(missing());
        assertEquals(1,reader.queues().size());assertEquals("%DLQ%"+core.getConsumerGroup(),reader.queues().get(0).topic());
    }
    @Test void nonexistentOrderDlqDoesNotPreventReadingReplayFailures() throws Exception {
        when(client.fetchSubscribeMessageQueues("%DLQ%"+core.getConsumerGroup())).thenThrow(missing());
        when(client.fetchSubscribeMessageQueues("%DLQ%"+props.getReplayConsumerGroup())).thenReturn(Set.of(new MessageQueue("%DLQ%"+props.getReplayConsumerGroup(),"broker",0)));
        assertEquals(1,reader.queues().size());
    }
    @Test void connectionErrorsAreNotSilentlyClassifiedAsAnEmptyDlq() throws Exception {
        when(client.fetchSubscribeMessageQueues(anyString())).thenThrow(new MQClientException("network",new IOException("offline")));
        assertThrows(MQClientException.class,reader::queues);
    }
}
