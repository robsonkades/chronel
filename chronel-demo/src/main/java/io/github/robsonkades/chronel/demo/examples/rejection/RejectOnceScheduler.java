package io.github.robsonkades.chronel.demo.examples.rejection;

import java.time.Instant;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

/**
 * Rejects the first submission in the {@code reject} profile to demonstrate recovery before handler execution.
 */
@Component("rejectOnce")
@Profile("reject")
class RejectOnceScheduler extends ThreadPoolTaskScheduler {
    private final AtomicBoolean firstSubmission = new AtomicBoolean(true);

    /**
     * Gives accepted executions the {@code RETRY-} thread prefix.
     */
    RejectOnceScheduler() {
        setThreadNamePrefix("RETRY-");
    }

    /**
     * Rejects the first submission and delegates subsequent requests to the Spring scheduler.
     *
     * @param task      work to dispatch
     * @param startTime requested start time
     * @return the future for an accepted submission
     * @throws RejectedExecutionException on the first submission or if the underlying pool refuses the task
     */
    @Override
    public ScheduledFuture<?> schedule(final Runnable task, final Instant startTime) {
        if (firstSubmission.getAndSet(false)) {
            throw new RejectedExecutionException("Demo: first submission rejected");
        }
        return super.schedule(task, startTime);
    }
}
