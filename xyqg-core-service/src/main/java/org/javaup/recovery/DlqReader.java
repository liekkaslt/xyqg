package org.javaup.recovery;

import java.util.List;

public interface DlqReader extends AutoCloseable {
    record Queue(String topic,String broker,int id) { }
    record Entry(byte[] body,String messageId) { }
    record Page(long nextOffset,List<Entry> entries,boolean retentionGap) { }
    List<Queue> queues() throws Exception;
    Page read(Queue queue,long offset,int limit) throws Exception;
    @Override void close();
}
