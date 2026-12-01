package org.javaup.recovery;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.rocketmq.client.apis.consumer.ConsumeResult;
import org.apache.rocketmq.client.apis.message.*;
import org.javaup.mapper.*;
import org.javaup.seckill.*;
import org.junit.jupiter.api.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderMessageHandlerTest {
    CoreOrderTransactionService transactions;
    CoreOrderSettlement settlement;
    FailureRecords failures;
    CoreReplayTaskMapper tasks;
    CoreMessageFailureMapper records;
    SimpleMeterRegistry metrics;
    OrderMessageHandler handler;
    Reservation r;
    @BeforeEach void init(){
        transactions=mock(CoreOrderTransactionService.class);settlement=mock(CoreOrderSettlement.class);failures=mock(FailureRecords.class);
        tasks=mock(CoreReplayTaskMapper.class);records=mock(CoreMessageFailureMapper.class);metrics=new SimpleMeterRegistry();handler=new OrderMessageHandler(transactions,settlement,failures,tasks,records,metrics);
        r=new Reservation();r.setOrderId("2125134564471918593");r.setTraceId("2125134564471918594");r.setUserId("1001");r.setVoucherId("42");r.setStatus("RESERVED");r.setReservedAtMs(1000);r.setValidUntilMs(Long.MAX_VALUE);
    }
    MessageView view(byte[] body,Map<String,String> properties){var view=mock(MessageView.class);when(view.getBody()).thenReturn(ByteBuffer.wrap(body));when(view.getProperties()).thenReturn(properties);var id=mock(MessageId.class);when(id.toString()).thenReturn("broker-message");when(view.getMessageId()).thenReturn(id);return view;}
    byte[] body(){return ReservationCodec.encode(r).getBytes(StandardCharsets.UTF_8);}
    OrderProcess process(){var p=new OrderProcess();p.setOrderId(Long.parseLong(r.getOrderId()));p.setStatus("CREATED");return p;}
    @Test void normalConsumptionUsesTheOriginalTransactionBeforeSettlement(){
        var p=process();when(transactions.consume(any())).thenReturn(p);assertEquals(ConsumeResult.SUCCESS,handler.consume(view(body(),Map.of()),false));
        var sequence=inOrder(transactions,settlement);sequence.verify(transactions).consume(argThat(value->value.getOrderId().equals(r.getOrderId())));sequence.verify(settlement).synchronize(p);verifyNoInteractions(tasks,records,failures);
    }
    @Test void replayHasToMatchItsPersistedOriginalBody(){
        var task=new ReplayTask();task.setFailureId(1L);task.setOrderId(Long.parseLong(r.getOrderId()));var f=new MessageFailure();f.setPayload(ReservationCodec.encode(r));f.setPayloadHash(ReservationCodec.hash(f.getPayload()));
        when(tasks.byKey("task")).thenReturn(task);when(records.selectById(1L)).thenReturn(f);when(transactions.consume(any())).thenReturn(process());
        assertEquals(ConsumeResult.SUCCESS,handler.consume(view(body(),Map.of("replayTask","task")),true));verify(transactions).consume(any());
    }
    @Test void forgedOrConflictingReplayDoesNotReachInventory(){
        var task=new ReplayTask();task.setFailureId(1L);task.setOrderId(Long.parseLong(r.getOrderId()));var f=new MessageFailure();f.setPayload("different");
        when(tasks.byKey("task")).thenReturn(task);when(records.selectById(1L)).thenReturn(f);
        assertEquals(ConsumeResult.FAILURE,handler.consume(view(body(),Map.of("replayTask","task")),true));verifyNoInteractions(transactions,settlement);verify(failures).captureSafely(any(),eq("broker-message"),any());
    }
    @Test void businessRollbackIsNotAcknowledgedAndItsFailureIsRecorded(){
        when(transactions.consume(any())).thenThrow(new IllegalStateException("db failure"));assertEquals(ConsumeResult.FAILURE,handler.consume(view(body(),Map.of()),false));verifyNoInteractions(settlement);verify(failures).captureSafely(any(),eq("broker-message"),any());
        assertEquals(1,metrics.get("seckill.core.consume").tag("lane","normal").tag("result","retry").counter().count());
    }
    @Test void invalidAndOversizedMessagesAreQuarantinedBeforeOpeningAnOrderTransaction(){
        assertEquals(ConsumeResult.FAILURE,handler.consume(view("bad".getBytes(StandardCharsets.UTF_8),Map.of()),false));
        assertEquals(ConsumeResult.FAILURE,handler.consume(view(new byte[ReservationCodec.MAX_BYTES+100],Map.of()),false));verifyNoInteractions(transactions,settlement);
    }
    @Test void sharedRecoveryPermitNeverAffectsForegroundAdmission(){
        var sender=mock(OrderMessageSender.class);var mapper=mock(CoreReplayTaskMapper.class);var permit=mock(RecoveryPermit.class);
        assertEquals("DEFERRED",new BackgroundOrderDispatcher(sender,mapper,permit).send(r));verifyNoInteractions(sender);
        when(mapper.managed(anyLong())).thenReturn(1);reset(permit);assertEquals("DEFERRED",new BackgroundOrderDispatcher(sender,mapper,permit).send(r));verifyNoInteractions(permit,sender);
    }
}
