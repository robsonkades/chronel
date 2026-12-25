/**
 * Discovery, payload binding and invocation of application handlers.
 *
 * <p>{@link io.github.robsonkades.chronel.scheduler.internal.registry.TaskRegistry} publishes an immutable
 * snapshot after Spring creates eager singletons. Discovery inspects target methods
 * and invokes the managed bean to preserve proxy advice. Names must be unique across
 * task beans and annotated methods. Input inference requires one exact class match.
 *
 * <p>The payload mapper keeps host codecs, disables default typing and checks JSON
 * structure and size. The worker resolves a row by name and decodes its payload
 * against the registered input type on every attempt.
 */
@NullMarked
package io.github.robsonkades.chronel.scheduler.internal.registry;

import org.jspecify.annotations.NullMarked;
