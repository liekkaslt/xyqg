package org.javaup.reminder;
import java.util.List;
public interface NoticeSignal { void changed(List<Long> users,String eventId); }
