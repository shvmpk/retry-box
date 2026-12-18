package com.shvmpk.retrybox.observability;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.config.WorkerIdentity;
import com.shvmpk.retrybox.observability.SystemStatus.BrokerHealthStatus;
import com.shvmpk.retrybox.observability.SystemStatus.BrokerStatus;
import com.shvmpk.retrybox.observability.SystemStatus.DependencyStatus;
import com.shvmpk.retrybox.observability.SystemStatus.OutboxStatus;
import com.shvmpk.retrybox.observability.SystemStatus.WorkerMode;
import com.shvmpk.retrybox.observability.SystemStatus.WorkerStatus;
import com.shvmpk.retrybox.outbox.OutboxPendingSnapshot;
import com.shvmpk.retrybox.outbox.OutboxRepository;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class SystemStatusService {

    private static final Logger log = LoggerFactory.getLogger(SystemStatusService.class);
    private static final int DB_PROBE_TIMEOUT_SECONDS = 2;

    private final RetryBoxProperties properties;
    private final WorkerIdentity workerIdentity;
    private final OutboxRepository outboxRepository;
    private final DataSource dataSource;
    private final Clock clock;
    private final ObjectProvider<WorkerStatusProbe> workerStatusProbe;
    private final ObjectProvider<BrokerStatusProbe> brokerStatusProbe;
    private final Object cacheLock = new Object();

    private volatile CachedStatus cachedStatus;

    public SystemStatusService(
            RetryBoxProperties properties,
            WorkerIdentity workerIdentity,
            OutboxRepository outboxRepository,
            DataSource dataSource,
            Clock clock,
            ObjectProvider<WorkerStatusProbe> workerStatusProbe,
            ObjectProvider<BrokerStatusProbe> brokerStatusProbe) {
        this.properties = properties;
        this.workerIdentity = workerIdentity;
        this.outboxRepository = outboxRepository;
        this.dataSource = dataSource;
        this.clock = clock;
        this.workerStatusProbe = workerStatusProbe;
        this.brokerStatusProbe = brokerStatusProbe;
    }

    public SystemStatus currentStatus() {
        CachedStatus cached = cachedStatus;
        if (cached != null && cached.isFresh(clock.instant())) {
            return cached.status();
        }
        synchronized (cacheLock) {
            Instant now = clock.instant();
            cached = cachedStatus;
            if (cached != null && cached.isFresh(now)) {
                return cached.status();
            }
            SystemStatus status = probeStatus(now);
            cachedStatus = new CachedStatus(status, now.plus(properties.status().cacheTtl()));
            return status;
        }
    }

    private SystemStatus probeStatus(Instant now) {
        DependencyStatus database = probeDatabase();
        OutboxStatus outbox = probeOutbox(now, database);
        BrokerStatus broker = probeBroker();
        WorkerStatus worker = inspectWorker();
        return new SystemStatus(now, properties.demo().enabled(), database, outbox, broker, worker);
    }

    private DependencyStatus probeDatabase() {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement("SELECT 1")) {
            statement.setQueryTimeout(DB_PROBE_TIMEOUT_SECONDS);
            statement.execute();
            return DependencyStatus.UP;
        } catch (SQLException | RuntimeException exception) {
            log.debug("Database status probe failed", exception);
            return DependencyStatus.DOWN;
        }
    }

    private OutboxStatus probeOutbox(Instant now, DependencyStatus database) {
        if (database == DependencyStatus.DOWN) {
            return new OutboxStatus(false, null, null);
        }
        try {
            OutboxPendingSnapshot snapshot = outboxRepository.pendingSnapshot();
            Long oldestAgeSeconds = Optional.ofNullable(snapshot.oldestPendingCreatedAt())
                    .map(createdAt ->
                            Math.max(0L, Duration.between(createdAt, now).toSeconds()))
                    .orElse(null);
            return new OutboxStatus(true, snapshot.pendingCount(), oldestAgeSeconds);
        } catch (RuntimeException exception) {
            log.debug("Outbox status probe failed", exception);
            return new OutboxStatus(false, null, null);
        }
    }

    private BrokerStatus probeBroker() {
        if (!properties.messaging().enabled()) {
            return new BrokerStatus(false, BrokerHealthStatus.DISABLED, null, null, null);
        }
        BrokerStatusProbe probe = brokerStatusProbe.getIfAvailable();
        if (probe == null) {
            return new BrokerStatus(true, BrokerHealthStatus.DOWN, null, null, null);
        }
        Optional<BrokerStatusProbe.BrokerSnapshot> snapshot = probe.inspect();
        return snapshot.map(s -> new BrokerStatus(
                        true, BrokerHealthStatus.UP, s.readyQueueDepth(), s.consumers(), s.deadLetterDepth()))
                .orElseGet(() -> new BrokerStatus(true, BrokerHealthStatus.DOWN, null, null, null));
    }

    private WorkerStatus inspectWorker() {
        if (!properties.worker().enabled()) {
            return new WorkerStatus(false, WorkerMode.DISABLED, false, false, null);
        }
        WorkerMode mode = properties.messaging().enabled() ? WorkerMode.MESSAGING : WorkerMode.POLLING;
        WorkerStatusProbe probe = workerStatusProbe.getIfAvailable();
        boolean running = probe != null && probe.isWorkerRunning();
        boolean acceptingWork = probe != null && probe.isAcceptingWork();
        return new WorkerStatus(true, mode, running, acceptingWork, workerIdentity.workerId());
    }

    private record CachedStatus(SystemStatus status, Instant expiresAt) {
        boolean isFresh(Instant now) {
            return now.isBefore(expiresAt);
        }
    }
}
