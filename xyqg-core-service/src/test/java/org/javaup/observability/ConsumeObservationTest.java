package org.javaup.observability;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.simple.*;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.apache.rocketmq.client.java.message.MessageViewImpl;
import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import java.sql.*;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.javaup.observability.ConsumeObservation.Phase.*;

class ConsumeObservationTest {
    MockClock clock=new MockClock();
    SimpleMeterRegistry registry=new SimpleMeterRegistry(SimpleConfig.DEFAULT,clock);
    double millis(String lane,String stage,String result) {
        return registry.get("seckill.core.consume.stage.duration").tags("lane",lane,"stage",stage,"result",result).timer().totalTime(TimeUnit.MILLISECONDS);
    }
    @Test void nestedScopesRestoreTheirParentAndDoNotLeakIntoTheNextCallback() {
        try(var outer=ConsumeObservation.open(registry,"normal")) {
            try(var timer=ConsumeObservation.phase(ORDER_LOCK)) { clock.add(Duration.ofMillis(7));timer.returned(); }
            try(var inner=ConsumeObservation.open(registry,"replay")) {
                try(var timer=ConsumeObservation.phase(ORDER_LOCK)) { clock.add(Duration.ofMillis(3));timer.returned(); }
            }
            try(var timer=ConsumeObservation.phase(ORDER_LOCK)) { clock.add(Duration.ofMillis(5));timer.returned(); }
        }
        try(var ignored=ConsumeObservation.phase(ORDER_LOCK)) { clock.add(Duration.ofSeconds(1)); }
        assertEquals(12,millis("normal","order_lock","returned"));assertEquals(3,millis("replay","order_lock","returned"));
        assertEquals(2,registry.get("seckill.core.consume.stage.duration").tags("lane","normal").timer().count());
    }
    @Test void nativeHikariMetricsMeasureActualAcquisitionAndPoolExhaustionWithoutChangingDatasourceType() throws Exception {
        try(var pool=new HikariDataSource()) {
            pool.setJdbcUrl("jdbc:h2:mem:pool_metrics_"+java.util.UUID.randomUUID());pool.setMaximumPoolSize(1);pool.setMinimumIdle(0);pool.setConnectionTimeout(250);
            pool.setMetricsTrackerFactory(new MicrometerMetricsTrackerFactory(registry));
            try(var held=pool.getConnection()){assertThrows(SQLTransientConnectionException.class,pool::getConnection);}
            assertTrue(registry.get("hikaricp.connections.acquire").timer().count()>=1);
            assertEquals(1,registry.get("hikaricp.connections.timeout").counter().count());
            assertNotNull(registry.get("hikaricp.connections.pending").gauge());
        }
    }
    @Test void sdkDecodeWaitDistinguishesRedeliveryAndDoesNotInventUnavailableOrNegativeSamples() {
        clock.add(Duration.ofSeconds(1));var view=mock(MessageViewImpl.class);
        when(view.getDecodeTimestamp()).thenReturn(clock.wallTime()-25);when(view.getDeliveryAttempt()).thenReturn(2);
        try(var scope=ConsumeObservation.open(registry,"replay")) {
            scope.clientWait(view);
            when(view.getDecodeTimestamp()).thenReturn(clock.wallTime()+10);scope.clientWait(view);
            scope.clientWait(mock(MessageView.class));
        }
        var timer=registry.get("seckill.core.consume.client.wait.duration").tags("lane","replay","attempt","redelivery").timer();
        assertEquals(1,timer.count());assertEquals(25,timer.totalTime(TimeUnit.MILLISECONDS));
        assertEquals(1,registry.get("seckill.core.consume.client.wait.unavailable").tag("reason","clock_or_timestamp").counter().count());
        assertEquals(1,registry.get("seckill.core.consume.client.wait.unavailable").tag("reason","unsupported_view").counter().count());
        assertTrue(registry.getMeters().stream().flatMap(m->m.getId().getTags().stream()).noneMatch(t->t.getKey().toLowerCase().contains("id")));
    }
}
