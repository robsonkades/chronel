package io.github.robsonkades.chronel.demo.examples.recurring;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.robsonkades.chronel.scheduler.TaskKey;

/**
 * Exposes the task keys and the latest computed balance for each customer.
 */
@RestController
@RequestMapping("/jobs/customers")
class CustomerController {
    private final CustomerStatements statements;

    /**
     * Reads the results of recurring statement calculations.
     *
     * @param statements source of task keys and balances
     */
    CustomerController(final CustomerStatements statements) {
        this.statements = statements;
    }

    /**
     * Lists the keys loaded or created at startup for use with the pause and resume endpoints.
     *
     * @return task keys indexed by customer ID
     */
    @GetMapping
    Map<Long, TaskKey> schedules() {
        return statements.schedules();
    }

    /**
     * Reads the last statement without running the calculation on the request thread.
     *
     * @param id customer ID
     * @return the last statement, or HTTP 204 before the first calculation
     * @throws ResponseStatusException with HTTP 404 for an unknown customer
     */
    @GetMapping("/{id}/statement")
    ResponseEntity<CustomerStatements.Statement> latest(@PathVariable final long id) {
        if (!statements.schedules().containsKey(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        final var statement = statements.latest(id);
        return statement == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(statement);
    }
}
