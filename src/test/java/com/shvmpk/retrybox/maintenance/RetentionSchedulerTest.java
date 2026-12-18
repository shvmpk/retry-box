package com.shvmpk.retrybox.maintenance;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.shvmpk.retrybox.config.RetryBoxProperties;
import com.shvmpk.retrybox.support.TestProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class RetentionSchedulerTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");

    @Test
    void deletesAgedRowsInBoundedBatchesUntilEachTableIsDrained() {
        RetentionRepository repository = mock(RetentionRepository.class);
        Instant cutoff = NOW.minus(Duration.ofDays(30));
        when(repository.deletePublishedOutboxBefore(cutoff, 1000)).thenReturn(1000, 1000, 250);
        when(repository.deleteTerminalJobEventsBefore(cutoff, 1000)).thenReturn(0);
        RetentionScheduler scheduler =
                scheduler(repository, retention(true, 1000, 10, Duration.ofDays(30), Duration.ofDays(30)));

        scheduler.sweep();

        verify(repository, times(3)).deletePublishedOutboxBefore(cutoff, 1000);
        verify(repository, times(1)).deleteTerminalJobEventsBefore(cutoff, 1000);
    }

    @Test
    void stopsAfterTheConfiguredMaximumNumberOfBatches() {
        RetentionRepository repository = mock(RetentionRepository.class);
        when(repository.deletePublishedOutboxBefore(anyInstant(), anyInt())).thenReturn(2);
        when(repository.deleteTerminalJobEventsBefore(anyInstant(), anyInt())).thenReturn(2);
        RetentionScheduler scheduler =
                scheduler(repository, retention(true, 2, 3, Duration.ofDays(30), Duration.ofDays(30)));

        scheduler.sweep();

        verify(repository, times(3)).deletePublishedOutboxBefore(anyInstant(), eq(2));
        verify(repository, times(3)).deleteTerminalJobEventsBefore(anyInstant(), eq(2));
    }

    @Test
    void usesSeparateRetentionWindowsForOutboxAndEvents() {
        RetentionRepository repository = mock(RetentionRepository.class);
        RetentionScheduler scheduler =
                scheduler(repository, retention(true, 100, 10, Duration.ofDays(7), Duration.ofDays(60)));

        scheduler.sweep();

        verify(repository).deletePublishedOutboxBefore(NOW.minus(Duration.ofDays(7)), 100);
        verify(repository).deleteTerminalJobEventsBefore(NOW.minus(Duration.ofDays(60)), 100);
    }

    @Test
    void doesNothingWhenRetentionIsDisabled() {
        RetentionRepository repository = mock(RetentionRepository.class);
        RetentionScheduler scheduler =
                scheduler(repository, retention(false, 1000, 10, Duration.ofDays(30), Duration.ofDays(30)));

        scheduler.sweep();

        verifyNoInteractions(repository);
    }

    @Test
    void continuesWithJobEventsWhenOutboxCleanupFails() {
        RetentionRepository repository = mock(RetentionRepository.class);
        when(repository.deletePublishedOutboxBefore(anyInstant(), anyInt()))
                .thenThrow(new DataAccessResourceFailureException("database unavailable"));
        when(repository.deleteTerminalJobEventsBefore(anyInstant(), anyInt())).thenReturn(4);
        RetentionScheduler scheduler =
                scheduler(repository, retention(true, 1000, 10, Duration.ofDays(30), Duration.ofDays(30)));

        scheduler.sweep();

        verify(repository, times(1)).deletePublishedOutboxBefore(anyInstant(), anyInt());
        verify(repository, times(1)).deleteTerminalJobEventsBefore(anyInstant(), anyInt());
    }

    private static Instant anyInstant() {
        return org.mockito.ArgumentMatchers.any(Instant.class);
    }

    private static RetentionScheduler scheduler(RetentionRepository repository, RetryBoxProperties.Retention config) {
        RetryBoxProperties properties = TestProperties.withRetention(config);
        return new RetentionScheduler(
                repository, mock(ScheduledThreadPoolExecutor.class), properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static RetryBoxProperties.Retention retention(
            boolean enabled, int batchSize, int maxBatches, Duration outboxAge, Duration eventAge) {
        return new RetryBoxProperties.Retention(
                enabled, Duration.ofHours(1), outboxAge, eventAge, batchSize, maxBatches);
    }
}
