/**
 * SQL statement templates used by the JDBC gateways.
 *
 * <p>{@link io.github.robsonkades.chronel.scheduler.internal.persistence.query.TaskKeySql} centralizes
 * versioned writes by composite key. The other builders specialize the acquisition
 * order, database clock, identifier types and grouped updates.
 * Parameter order and projected column positions are part of the contract with
 * the corresponding gateway. Bind task data separately from SQL fragments.
 *
 * <p>The installation scripts reside under {@code io/github/robsonkades/chronel/scheduler/} in the
 * starter JAR. Queries that force an index require the matching queue layout.
 */
@NullMarked
package io.github.robsonkades.chronel.scheduler.internal.persistence.query;

import org.jspecify.annotations.NullMarked;
