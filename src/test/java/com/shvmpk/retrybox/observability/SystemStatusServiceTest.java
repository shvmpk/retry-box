package com.shvmpk.retrybox.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.config.WorkerIdentity;
import com.shvmpk.retrybox.outbox.OutboxPendingSnapshot;
import com.shvmpk.retrybox.outbox.OutboxRepository;
import com.shvmpk.retrybox.support.TestProperties;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class SystemStatusServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");

    @Test
    void reportsDemoModePollingWorkerAndOutboxFailureIndependently() throws Exception {
        RetryBoxProperties base = TestProperties.defaults();
        RetryBoxProperties properties = new RetryBoxProperties(
                new RetryBoxProperties.Worker(
                        true,
                        base.worker().concurrency(),
                        base.worker().queueCapacity(),
                        base.worker().pollInterval(),
                        base.worker().leaseDuration(),
                        base.worker().heartbeatInterval(),
                        base.worker().maxExecutionTime(),
                        base.worker().shutdownGrace()),
                base.retry(),
                base.admission(),
                base.tenants(),
                base.recovery(),
                new RetryBoxProperties.Messaging(
                        false,
                        base.messaging().outboxPollInterval(),
                        base.messaging().publisherBatchSize(),
                        base.messaging().publisherLease(),
                        base.messaging().publishConfirmTimeout(),
                        base.messaging().publishInitialBackoff(),
                        base.messaging().publishMaxBackoff(),
                        base.messaging().consumerRetryDelay(),
                        base.messaging().consumerMaxRetries()),
                new RetryBoxProperties.Demo(true, "demo"),
                base.status(),
                base.retention());

        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement("SELECT 1")).thenReturn(statement);

        OutboxRepository outboxRepository = mock(OutboxRepository.class);
        when(outboxRepository.pendingSnapshot()).thenThrow(new IllegalStateException("outbox query failed"));

        WorkerStatusProbe workerProbe = mock(WorkerStatusProbe.class);
        when(workerProbe.isWorkerRunning()).thenReturn(true);
        when(workerProbe.isAcceptingWork()).thenReturn(true);

        @SuppressWarnings("unchecked")
        ObjectProvider<WorkerStatusProbe> workerProvider = mock(ObjectProvider.class);
        when(workerProvider.getIfAvailable()).thenReturn(workerProbe);
        @SuppressWarnings("unchecked")
        ObjectProvider<BrokerStatusProbe> brokerProvider = mock(ObjectProvider.class);

        SystemStatusService service = new SystemStatusService(
                properties,
                new WorkerIdentity(),
                outboxRepository,
                dataSource,
                Clock.fixed(NOW, ZoneOffset.UTC),
                workerProvider,
                brokerProvider);

        SystemStatus status = service.currentStatus();

        assertThat(status.generatedAt()).isEqualTo(NOW);
        assertThat(status.demoMode()).isTrue();
        assertThat(status.database()).isEqualTo(SystemStatus.DependencyStatus.UP);
        assertThat(status.outbox()).isEqualTo(new SystemStatus.OutboxStatus(false, null, null));
        assertThat(status.broker())
                .isEqualTo(new SystemStatus.BrokerStatus(
                        false, SystemStatus.BrokerHealthStatus.DISABLED, null, null, null));
        assertThat(status.worker().enabled()).isTrue();
        assertThat(status.worker().mode()).isEqualTo(SystemStatus.WorkerMode.POLLING);
        assertThat(status.worker().running()).isTrue();
        assertThat(status.worker().acceptingWork()).isTrue();
        assertThat(status.worker().workerId()).isNotBlank();
    }

    @Test
    void computesOldestPendingAgeClampedAtZero() throws Exception {
        RetryBoxProperties properties = TestProperties.defaults();
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement("SELECT 1")).thenReturn(statement);

        OutboxRepository outboxRepository = mock(OutboxRepository.class);
        when(outboxRepository.pendingSnapshot()).thenReturn(new OutboxPendingSnapshot(2L, NOW.minusSeconds(42)));

        @SuppressWarnings("unchecked")
        ObjectProvider<WorkerStatusProbe> workerProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<BrokerStatusProbe> brokerProvider = mock(ObjectProvider.class);

        SystemStatusService service = new SystemStatusService(
                properties,
                new WorkerIdentity(),
                outboxRepository,
                dataSource,
                Clock.fixed(NOW, ZoneOffset.UTC),
                workerProvider,
                brokerProvider);

        SystemStatus status = service.currentStatus();
        assertThat(status.outbox()).isEqualTo(new SystemStatus.OutboxStatus(true, 2L, 42L));
    }

    @Test
    void cachesTheSnapshotForTheConfiguredTtl() throws Exception {
        RetryBoxProperties properties = TestProperties.withStatus(new RetryBoxProperties.Status(Duration.ofSeconds(3)));
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement("SELECT 1")).thenReturn(statement);

        OutboxRepository outboxRepository = mock(OutboxRepository.class);
        when(outboxRepository.pendingSnapshot()).thenReturn(new OutboxPendingSnapshot(1L, NOW.minusSeconds(10)));

        @SuppressWarnings("unchecked")
        ObjectProvider<WorkerStatusProbe> workerProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<BrokerStatusProbe> brokerProvider = mock(ObjectProvider.class);

        MutableClock clock = new MutableClock(NOW);
        SystemStatusService service = new SystemStatusService(
                properties, new WorkerIdentity(), outboxRepository, dataSource, clock, workerProvider, brokerProvider);

        SystemStatus first = service.currentStatus();
        clock.set(NOW.plusSeconds(2));
        SystemStatus cached = service.currentStatus();

        assertThat(cached).isSameAs(first);
        verify(dataSource, times(1)).getConnection();
        verify(outboxRepository, times(1)).pendingSnapshot();

        clock.set(NOW.plusSeconds(3));
        SystemStatus refreshed = service.currentStatus();

        assertThat(refreshed.generatedAt()).isEqualTo(NOW.plusSeconds(3));
        verify(dataSource, times(2)).getConnection();
        verify(outboxRepository, times(2)).pendingSnapshot();
    }

    private static final class MutableClock extends Clock {

        private volatile Instant instant;

        private MutableClock(Instant initial) {
            this.instant = initial;
        }

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
