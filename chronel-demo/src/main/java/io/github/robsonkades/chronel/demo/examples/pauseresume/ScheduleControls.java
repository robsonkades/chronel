package io.github.robsonkades.chronel.demo.examples.pauseresume;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.robsonkades.chronel.demo.examples.recurring.CustomerStatements;
import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
import io.github.robsonkades.chronel.scheduler.TaskKey;

/**
 * Pauses and resumes a single customer by reusing its generated task key.
 */
@RestController
@RequestMapping("/jobs/customers/{id}")
class ScheduleControls {
    private final CustomerStatements statements;
    private final ChronelScheduler scheduler;

    /**
     * Connects customer IDs to the Chronel control operations.
     *
     * @param statements owner of the per-customer keys
     * @param scheduler  controls the stored instances
     */
    ScheduleControls(final CustomerStatements statements, final ChronelScheduler scheduler) {
        this.statements = statements;
        this.scheduler = scheduler;
    }

    /**
     * Prevents new acquisitions for the selected customer. A running attempt may still finish.
     *
     * @param id customer ID
     * @throws ResponseStatusException with HTTP 404 if the customer or stored instance is missing
     */
    @PostMapping("/pause")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void pause(@PathVariable final long id) {
        if (!scheduler.pause(key(id))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    /**
     * Makes the existing instance eligible at its stored due time, which may already have passed.
     *
     * @param id customer ID
     * @throws ResponseStatusException with HTTP 404 if the customer or stored instance is missing
     */
    @PostMapping("/resume")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void resume(@PathVariable final long id) {
        if (!scheduler.resume(key(id))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    /**
     * Resolves the original key rather than creating a second recurrence.
     *
     * @param id customer ID
     * @return the existing task key
     * @throws ResponseStatusException with HTTP 404 if the customer is unknown
     */
    private TaskKey key(final long id) {
        final var key = statements.schedules().get(id);
        if (key == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return key;
    }
}
