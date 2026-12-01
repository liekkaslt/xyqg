package org.javaup.activity;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ActivityReadGuardTest {
    static class PausedRemoval extends ConcurrentHashMap<Long,CompletableFuture<String>> {
        final CountDownLatch removing=new CountDownLatch(1),release=new CountDownLatch(1);
        @Override public boolean remove(Object key,Object value) {
            removing.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError("cleanup not released");}
            catch(InterruptedException error){Thread.currentThread().interrupt();throw new AssertionError(error);}
            return super.remove(key,value);
        }
    }
    ActivityReadGuard guard(){var props=new ActivityCacheProperties();props.setWaitMillis(3000);return new ActivityReadGuard(props,new SimpleMeterRegistry());}
    @Test void completedResultIsNotPublishedUntilItsInflightEntryHasBeenRemoved() throws Exception {
        var loading=new PausedRemoval();var caller=Executors.newSingleThreadExecutor();
        try(var guard=guard()) {
            var result=caller.submit(()->guard.coalesce(loading,42,"cache",()->"old-version"));
            try{assertTrue(loading.removing.await(2,TimeUnit.SECONDS));assertFalse(loading.get(42L).isDone(),"Old completed futures must never remain joinable");}
            finally{loading.release.countDown();}
            assertEquals("old-version",result.get(3,TimeUnit.SECONDS));assertTrue(loading.isEmpty());
            assertEquals("new-version",guard.coalesce(loading,42,"cache",()->"new-version"));
        }finally{loading.release.countDown();caller.shutdownNow();}
    }
    @Test void failedResultsAlsoReleaseTheInflightSlotBeforeTheCallerCanRetry() throws Exception {
        var loading=new PausedRemoval();var caller=Executors.newSingleThreadExecutor();
        try(var guard=guard()) {
            var result=caller.submit(()->guard.coalesce(loading,42,"cache",()->{throw new IllegalStateException("stale fill rejected");}));
            try{assertTrue(loading.removing.await(2,TimeUnit.SECONDS));assertFalse(loading.get(42L).isDone());}
            finally{loading.release.countDown();}
            assertInstanceOf(IllegalStateException.class,assertThrows(ExecutionException.class,()->result.get(3,TimeUnit.SECONDS)).getCause());
            assertTrue(loading.isEmpty());assertEquals("recovered",guard.coalesce(loading,42,"cache",()->"recovered"));
        }finally{loading.release.countDown();caller.shutdownNow();}
    }
}
