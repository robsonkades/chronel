package io.github.robsonkades.chronel.demo.examples.schedulers;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import io.github.robsonkades.chronel.demo.examples.support.JobLog;
import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
import io.github.robsonkades.chronel.scheduler.ChronelTask;

/**
 * Submits four one-time tasks that share a scheduler selected by the {@code finance} qualifier.
 */
@Component
@Profile({"pools", "single"})
public class QuarterlyExports implements ApplicationRunner {
    /**
     * Selects the reporting period for one CSV file.
     *
     * @param quarter calendar quarter from 1 to 4
     */
    record Export(int quarter) {
    }

    private final ChronelScheduler scheduler;
    private final JdbcClient database;
    private final Map<Integer, String> files = new ConcurrentHashMap<>();

    /**
     * Uses the invoice ledger as the source for each submitted export.
     *
     * @param scheduler Chronel submission API
     * @param database  source of invoice rows
     */
    QuarterlyExports(final ChronelScheduler scheduler, final JdbcClient database) {
        this.scheduler = scheduler;
        this.database = database;
    }

    /**
     * Queues a separate request for each quarter of 2025.
     *
     * @param args application arguments, unused
     */
    @Override
    public void run(final ApplicationArguments args) {
        for (int quarter = 1; quarter <= 4; quarter++) {
            scheduler.enqueue(new Export(quarter));
        }
    }

    /**
     * Builds a CSV in invoice order using an inclusive start date and an exclusive end date.
     *
     * @param request quarter to export
     */
    @ChronelTask(value = "export", scheduler = "finance")
    public void export(final Export request) {
        final var quarter = request.quarter();
        JobLog.info("Export " + quarter + " started");
        final var start = LocalDate.of(2025, 1, 1).plusMonths(3L * (quarter - 1));
        final var rows = database
                .sql("""
                        select number, customer_id, issued_on, amount from demo_invoice
                        where issued_on >= ? and issued_on < ? order by number
                        """)
                .params(start, start.plusMonths(3))
                .query((row, index) -> String.join(",", row.getString("number"), row.getString("customer_id"), row.getString("issued_on"), row.getString("amount")))
                .list();
        files.put(quarter, "invoice,customer,issued_on,amount\r\n" + String.join("\r\n", rows) + "\r\n");
        JobLog.info("Export " + quarter + " completed");
    }

    /**
     * Lists completed exports for the next fixed-rate publication.
     *
     * @return sorted quarter numbers
     */
    public List<Integer> readyQuarters() {
        return files.keySet().stream().sorted().toList();
    }

    /**
     * Finds an export independently of the last published index.
     *
     * @param quarter quarter number
     * @return the CSV, or {@code null} until the export is available
     */
    @Nullable String file(final int quarter) {
        return files.get(quarter);
    }
}
