package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;

import io.github.robsonkades.chronel.scheduler.exception.TaskPersistenceException;
import io.github.robsonkades.chronel.scheduler.exception.TaskRegistryException;
import io.github.robsonkades.chronel.scheduler.internal.TaskIdentifiers;

/**
 * Represents a stable selection shared by workers regardless of bean discovery order.
 *
 * @param id    hexadecimal digest of the canonical name list
 * @param names validated names in natural order
 */
record Membership(String id, List<String> names) {
    /**
     * Validates and sorts the names before hashing their newline-separated ASCII representation.
     *
     * @param definitions distinct names handled by one selection
     * @return the canonical membership
     */
    static Membership of(final Set<String> definitions) {
        definitions.forEach(TaskIdentifiers::validateName);
        final var names = definitions.stream().sorted().toList();
        // The key alphabet excludes newlines, so the sorted representation is unambiguous.
        try {
            final var digest = MessageDigest.getInstance("SHA-256");
            final var data = String.join("\n", names).getBytes(StandardCharsets.US_ASCII);
            return new Membership(HexFormat.of().formatHex(digest.digest(data)), names);
        } catch (final NoSuchAlgorithmException ex) {
            throw new TaskPersistenceException("Cannot compute the registry ID without SHA-256", ex);
        }
    }

    /**
     * Reuses an identical snapshot or publishes missing membership in pages of 512 within one transaction.
     *
     * @param jdbc    JDBC template for the queue data source
     * @param dialect publication syntax for the queue database
     * @throws TaskRegistryException if an existing snapshot is incomplete or inconsistent
     */
    void publish(final JdbcTemplate jdbc, final Dialect dialect) {
        TaskJdbc.requireTransaction(jdbc);
        final var parameter = dialect == Dialect.SQL_SERVER ? "cast(? as varchar(64))" : "?";
        final var stored = jdbc.queryForList(
                "select task_name from chronel_registry where registry_id=" + parameter + " order by task_name",
                String.class,
                id
        );
        if (stored.equals(names)) {
            return;
        }
        if (!stored.isEmpty()) {
            throw new TaskRegistryException("Unexpected membership for registry " + id);
        }
        // Concurrent starters insert in the same order. Publish the snapshot in one transaction.
        for (int from = 0; from < names.size(); from += 512) {
            final var page = names.subList(from, Math.min(from + 512, names.size()));
            jdbc.batchUpdate(
                    dialect.insert, TaskJdbc.batch(
                            page, (ps, name) -> {
                                ps.setString(1, id);
                                ps.setString(2, name);
                            }
                    )
            );
        }
    }

    /**
     * Dialect-specific statements for publishing the same membership concurrently.
     */
    enum Dialect {
        /**
         * Ignores a conflicting membership key.
         */
        POSTGRES("insert into chronel_registry (registry_id,task_name) values (?,?) " + "on conflict (registry_id,task_name) do nothing"),
        /**
         * Merges on the composite registry key.
         */
        H2("merge into chronel_registry (registry_id,task_name) key(registry_id,task_name) values (?,?)"),
        /**
         * Leaves an existing name unchanged on duplicate key.
         */
        MYSQL("insert into chronel_registry (registry_id,task_name) values (?,?) " + "on duplicate key update task_name=task_name"),
        /**
         * Locks the key range while checking for an existing name.
         */
        SQL_SERVER("""
                declare @id varchar(64)=?, @name varchar(128)=?;
                if not exists (select 1 from chronel_registry with (updlock,holdlock)
                               where registry_id=@id and task_name=@name)
                    insert into chronel_registry (registry_id,task_name) values (@id,@name)
                """);

        /**
         * Statement accepting the registry ID followed by a single name.
         */
        final String insert;

        /**
         * Associates a publication statement with its database.
         *
         * @param insert parameterized statement for one member
         */
        Dialect(final String insert) {
            this.insert = insert;
        }
    }
}
