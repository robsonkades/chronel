/**
 * Persistent one-time and recurring tasks for Spring Boot applications.
 *
 * <h2>Choose a task model</h2>
 * <table class="striped">
 * <caption>How definitions become stored instances</caption>
 * <thead><tr><th scope="col">Goal</th><th scope="col">Definition</th><th scope="col">Creation</th></tr></thead>
 * <tbody>
 * <tr><th scope="row">Run once</th>
 * <td>{@link io.github.robsonkades.chronel.scheduler.ChronelTask @ChronelTask} or {@link io.github.robsonkades.chronel.scheduler.Task.OneTime}</td>
 * <td>{@link io.github.robsonkades.chronel.scheduler.ChronelScheduler#enqueue(Object) enqueue} for immediate eligibility or
 * {@link io.github.robsonkades.chronel.scheduler.ChronelScheduler#schedule(Object, java.time.Instant) schedule} for a due time</td></tr>
 * <tr><th scope="row">Repeat per customer or payload</th>
 * <td>The same typed handler as a one-time submission</td>
 * <td>{@link io.github.robsonkades.chronel.scheduler.ChronelScheduler#scheduleRecurring(Object, io.github.robsonkades.chronel.scheduler.Schedule)
 * scheduleRecurring} creates a new row and key on every call</td></tr>
 * <tr><th scope="row">Repeat a method without a payload</th>
 * <td>{@link io.github.robsonkades.chronel.scheduler.ChronelScheduled @ChronelScheduled} or {@link io.github.robsonkades.chronel.scheduler.Task.Recurring}</td>
 * <td>Worker startup registers one row per definition with ID {@code recurring}</td></tr>
 * </tbody>
 * </table>
 *
 * <h2>Prepare the application</h2>
 * <p>Provide a Spring-managed JDBC data source, a transaction manager for that data
 * source and a Jackson mapper. Install one matching schema from
 * {@code classpath:io/github/robsonkades/chronel/scheduler/} before the first queue operation.
 * The host application owns schema installation. For an empty embedded H2 database
 * using Spring SQL initialization, the following setting selects the supplied script.
 * {@snippet lang = "properties":
 * spring.sql.init.schema-locations=classpath:io/github/robsonkades/chronel/scheduler/schema-h2.sql
 *}
 *
 * <p>For a server database, select {@code schema-postgresql.sql}, {@code schema-mysql.sql}
 * or {@code schema-sqlserver.sql}. The MySQL and SQL Server striped modes each require
 * their own {@code -striped.sql} layout. See
 * {@link io.github.robsonkades.chronel.scheduler.ChronelProperties.Acquisition} before enabling a specialized mode.
 *
 * <h2>Register a handler and submit work</h2>
 * <p>Place this component in a package scanned by Spring. Call {@code submit}
 * from an application service after startup. In a real handler, use the invoice
 * number or another business identifier to make the side effect idempotent.
 * {@snippet :
 * import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
 * import io.github.robsonkades.chronel.scheduler.ChronelTask;
 * import io.github.robsonkades.chronel.scheduler.TaskKey;
 * import org.springframework.stereotype.Component;
 *
 * @Component
 * class Invoices {
 *     record Invoice(long number) {}
 *
 *     @ChronelTask("invoice.send")
 *     public void send(Invoice invoice) {
 *         System.out.println("Sending invoice " + invoice.number());
 *     }
 *
 *     TaskKey submit(ChronelScheduler scheduler, long number) {
 *         return scheduler.enqueue(new Invoice(number));
 *     }
 * }
 *}
 *
 * <p>Keep the returned {@link io.github.robsonkades.chronel.scheduler.TaskKey} for
 * {@link io.github.robsonkades.chronel.scheduler.ChronelScheduler#pause(io.github.robsonkades.chronel.scheduler.TaskKey) pause}
 * and {@link io.github.robsonkades.chronel.scheduler.ChronelScheduler#resume(io.github.robsonkades.chronel.scheduler.TaskKey) resume}.
 * Use a stable definition name across deployments. Every worker handling that name
 * must understand the stored JSON. Limit access to the queue and authorize control
 * operations in the host application.
 *
 * <h2>Transactions and delivery</h2>
 * <ol>
 * <li>A submission joins the caller's transaction. Use the same transaction manager
 * and data source for business writes that must commit with the new task.
 * Rollback discards both the insert and its local wake-up.</li>
 * <li>A worker claims eligible rows under lock and commits before running the handler.
 * The handler can start its own application transaction. Finish synchronous work
 * before returning so Chronel can determine the attempt's outcome.</li>
 * <li>Chronel checks the attempt token and lease before confirming completion.
 * A crash after a side effect and before confirmation may cause another delivery.
 * A successful one-time task is deleted. Recurring instances advance to their
 * next due time.</li>
 * <li>A failed or expired attempt can retry after the configured delay. When
 * the budget is exhausted, a one-time row is paused and a valid recurrence
 * advances to its next occurrence with a fresh budget.</li>
 * </ol>
 *
 * <h2>Operate the worker</h2>
 * <p>Use {@code chronel.worker-enabled=false} to submit work without polling or
 * creating static recurrences on this node. See {@link io.github.robsonkades.chronel.scheduler.ChronelProperties}
 * for defaults, limits and acquisition modes. To request application shutdown from
 * a handler, call {@link io.github.robsonkades.chronel.scheduler.ChronelShutdown#request()} and return.
 */
@NullMarked
package io.github.robsonkades.chronel.scheduler;

import org.jspecify.annotations.NullMarked;
