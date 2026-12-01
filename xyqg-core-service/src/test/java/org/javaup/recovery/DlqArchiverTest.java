package org.javaup.recovery;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.javaup.mapper.CoreMessageFailureMapper;
import org.javaup.reconciliation.ReconcileCursor;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.mockito.Mockito.*;

class DlqArchiverTest {
    DlqReader reader;
    FailureRecords records;
    CoreMessageFailureMapper mapper;
    DlqArchiver archiver;
    @BeforeEach void init() throws Exception {
        reader=mock(DlqReader.class);records=mock(FailureRecords.class);mapper=mock(CoreMessageFailureMapper.class);
        var queue=new DlqReader.Queue("%DLQ%test","broker",0);when(reader.queues()).thenReturn(List.of(queue));
        when(mapper.claimCursor(anyString(),anyString(),anyInt())).thenAnswer(call->{var cursor=new ReconcileCursor();cursor.setLastId(4L);cursor.setLeaseToken(call.getArgument(1));when(mapper.cursor(call.getArgument(0))).thenReturn(cursor);return 1;});
        when(reader.read(queue,4,10)).thenReturn(new DlqReader.Page(5,List.of(new DlqReader.Entry(new byte[]{1},"message")),false));
        when(records.record(any(),anyString(),eq(true),anyString())).thenReturn(new MessageFailure());archiver=new DlqArchiver(reader,records,mapper,new RecoveryProperties(),new SimpleMeterRegistry());
    }
    @Test void archivePageUsesItsOwnedPersistentOffsetAndThenReleasesLease() throws Exception {
        archiver.tick();verify(reader).read(any(),eq(4L),eq(10));verify(records).archive(anyString(),anyString(),eq(5L),anyList());verify(mapper).releaseCursor(anyString(),anyString());
    }
    @Test void failedDatabaseArchiveDoesNotAdvanceOffsetOrDeleteBrokerMessages() throws Exception {
        doThrow(new IllegalStateException("database lost")).when(records).archive(anyString(),anyString(),anyLong(),anyList());archiver.tick();verify(mapper,never()).advanceCursor(anyString(),anyString(),anyLong());verify(mapper).releaseCursor(anyString(),anyString());
    }
    @Test void otherScannerOwnershipPreventsPullingTheSameQueuePage() throws Exception {
        doReturn(0).when(mapper).claimCursor(anyString(),anyString(),anyInt());archiver.tick();verify(reader,never()).read(any(),anyLong(),anyInt());verify(records,never()).archive(anyString(),anyString(),anyLong(),anyList());
    }
}
