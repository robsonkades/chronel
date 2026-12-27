package io.github.robsonkades.chronel.scheduler.internal.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Set;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.robsonkades.chronel.scheduler.ChronelProperties.Acquisition;
import io.github.robsonkades.chronel.scheduler.exception.ChronelConfigurationException;

/**
 * Select one gateway when the registry is ready and the first transaction requests it.
 */
public final class TaskGatewayFactory {
    /**
     * Centralizes construction of dialect-specific gateways.
     */
    private TaskGatewayFactory() {
    }

    /**
     * Selects the database implementation from JDBC metadata and checks mode compatibility.
     *
     * @param jdbc        JDBC template for the queue data source
     * @param names       task names visible to this selection
     * @param acquisition configured acquisition mode
     * @return a gateway for the supplied task names
     * @throws ChronelConfigurationException if the requested mode is unavailable for the detected product
     */
    public static TaskGateway create(final JdbcTemplate jdbc, final Set<String> names, final Acquisition acquisition) {
        return Objects.requireNonNull(jdbc.execute((ConnectionCallback<TaskGateway>) connection -> {

            final var metadata = connection.getMetaData();
            final var product = metadata.getDatabaseProductName();
            final var registry = acquisition == Acquisition.REGISTRY;
            final var join = acquisition == Acquisition.POSTGRESQL_JOIN;
            final var output = acquisition == Acquisition.SQLSERVER_OUTPUT;
            final var striped = acquisition == Acquisition.SQLSERVER_STRIPED;

            if ((output || striped) && !"Microsoft SQL Server".equals(product)) {
                throw new ChronelConfigurationException("Selected acquisition requires SQL Server");
            }

            final var mysqlStriped = acquisition == Acquisition.MYSQL_STRIPED;
            if (mysqlStriped && (!"MySQL".equals(product) || metadata.getDatabaseMajorVersion() < 8)) {
                throw new ChronelConfigurationException("chronel.acquisition=mysql-striped requires MySQL 8 or later");
            }

            if (join && !"PostgreSQL".equals(product)) {
                throw new ChronelConfigurationException("chronel.acquisition=postgresql-join requires PostgreSQL");
            }

            return switch (product) {
                case "PostgreSQL" -> new PostgresTaskGateway(jdbc, names, join || registry);
                case "MySQL" -> metadata.getDatabaseMajorVersion() >= 8 ? new MySqlTaskGateway(
                        jdbc,
                        names,
                        registry || mysqlStriped,
                        mysqlStriped
                ) : new StandardTaskGateway(
                        jdbc,
                        names,
                        false,
                        registry
                );
                case "Microsoft SQL Server" ->
                        new SqlServerTaskGateway(jdbc, names, acquisition, output && snapshotReads(connection));
                case "H2" -> new StandardTaskGateway(jdbc, names, true, registry);
                default -> {
                    if (registry) {
                        throw new ChronelConfigurationException("No registry dialect for " + product);
                    }
                    yield new StandardTaskGateway(jdbc, names, false);
                }
            };
        }));
    }

    /**
     * Reads the SQL Server snapshot option used to select the single-name grant plan.
     *
     * @param connection connection to the queue database
     * @return whether read committed snapshot isolation is enabled
     * @throws SQLException if the JDBC operation fails
     */
    private static boolean snapshotReads(final Connection connection) throws SQLException {
        try (var statement = connection.createStatement(); var result = statement.executeQuery(
                "select is_read_committed_snapshot_on from sys.databases where database_id=db_id()")) {
            return result.next() && result.getBoolean(1);
        }
    }
}
