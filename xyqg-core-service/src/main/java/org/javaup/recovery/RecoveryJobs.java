package org.javaup.recovery;

import org.slf4j.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

@Component
public class RecoveryJobs {
    private static final Logger log=LoggerFactory.getLogger(RecoveryJobs.class);
    private final ReplayWorker worker;
    private final DlqArchiver archiver;
    private final ThreadPoolTaskExecutor replay,dlq;
    public RecoveryJobs(ReplayWorker worker,DlqArchiver archiver,@Qualifier("replayExecutor") ThreadPoolTaskExecutor replay,@Qualifier("dlqExecutor") ThreadPoolTaskExecutor dlq){this.worker=worker;this.archiver=archiver;this.replay=replay;this.dlq=dlq;}
    @Scheduled(initialDelay=5000,fixedDelay=1000) public void replay(){submit(replay,worker::tick);}
    @Scheduled(initialDelay=10000,fixedDelay=10000) public void archive(){submit(dlq,archiver::tick);}
    private void submit(ThreadPoolTaskExecutor executor,Runnable action){
        try{executor.execute(()->{try{action.run();}catch(Exception e){log.warn("CORE_RECOVERY_JOB_RETRY",e);}});}
        catch(TaskRejectedException busy){/* One bounded worker already owns this round. */}
    }
}
