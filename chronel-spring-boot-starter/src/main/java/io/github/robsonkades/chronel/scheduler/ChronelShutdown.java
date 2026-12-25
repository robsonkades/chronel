package io.github.robsonkades.chronel.scheduler;

import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.context.ConfigurableApplicationContext;

import io.github.robsonkades.chronel.scheduler.internal.worker.TaskWorker;

/**
 * Requests graceful application shutdown from a running handler. The handler must
 * return to allow completion of its database transaction. Do not wait for the
 * context to close inside the handler.
 *
 * <p>This bean is available when the local worker is enabled. Calling
 * {@link #request()} closes the owning Spring application context, affecting
 * other components as well as Chronel. Use {@link ChronelScheduler#pause}
 * to suspend a single stored instance.
 *
 * <p>Shutdown cancels queued handoffs that have not started. The worker
 * keeps renewing running claims while it waits for handlers and completion
 * transactions. Allow enough time for this drain before forcibly terminating
 * the process. A forced exit can leave attempts for lease recovery.
 */
public final class ChronelShutdown {
    /**
     * Context closed by the dedicated shutdown thread.
     */
    private final ConfigurableApplicationContext context;
    /**
     * Closes admission before the context starts releasing resources.
     */
    private final TaskWorker worker;
    /**
     * Elects the single caller that starts context closure.
     */
    private final AtomicBoolean requested = new AtomicBoolean();

    /**
     * Associates this shutdown handle with one worker and its owning application.
     *
     * @param context Spring context that owns the worker
     * @param worker  local worker to stop accepting work
     */
    ChronelShutdown(final ConfigurableApplicationContext context, final TaskWorker worker) {
        this.context = context;
        this.worker = worker;
    }

    /**
     * Stops admission and initiates context closure on a separate thread.
     * Repeated requests share the same shutdown.
     */
    public void request() {
        worker.stopAccepting();
        if (requested.compareAndSet(false, true)) {
            Thread.ofPlatform().name("chronel-shutdown").daemon(false).start(context::close);
        }
    }
}
