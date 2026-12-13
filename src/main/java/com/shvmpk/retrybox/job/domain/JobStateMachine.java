package com.shvmpk.retrybox.job.domain;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public final class JobStateMachine {

    private static final Map<JobStatus, Set<JobStatus>> ALLOWED_TRANSITIONS = transitions();

    private JobStateMachine() {}

    public static void assertTransition(JobStatus from, JobStatus to) {
        if (!isAllowed(from, to)) {
            throw new InvalidJobStateException(from, to);
        }
    }

    public static boolean isAllowed(JobStatus from, JobStatus to) {
        return ALLOWED_TRANSITIONS.getOrDefault(from, Set.of()).contains(to);
    }

    public static Set<JobStatus> allowedTargets(JobStatus from) {
        return Set.copyOf(ALLOWED_TRANSITIONS.getOrDefault(from, Set.of()));
    }

    private static Map<JobStatus, Set<JobStatus>> transitions() {
        Map<JobStatus, Set<JobStatus>> transitions = new EnumMap<>(JobStatus.class);
        transitions.put(JobStatus.PENDING, EnumSet.of(JobStatus.RUNNING, JobStatus.CANCELLED));
        transitions.put(
                JobStatus.RUNNING,
                EnumSet.of(JobStatus.COMPLETED, JobStatus.RETRY_WAIT, JobStatus.DEAD, JobStatus.CANCELLED));
        transitions.put(JobStatus.RETRY_WAIT, EnumSet.of(JobStatus.PENDING, JobStatus.CANCELLED));
        transitions.put(JobStatus.DEAD, EnumSet.of(JobStatus.PENDING));
        transitions.put(JobStatus.COMPLETED, EnumSet.noneOf(JobStatus.class));
        transitions.put(JobStatus.CANCELLED, EnumSet.noneOf(JobStatus.class));
        return Map.copyOf(transitions);
    }
}
