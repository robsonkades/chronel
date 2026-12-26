package io.github.robsonkades.chronel.demo.examples.fixedrate;

import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.robsonkades.chronel.demo.examples.schedulers.QuarterlyExports;
import io.github.robsonkades.chronel.demo.examples.support.JobLog;
import io.github.robsonkades.chronel.scheduler.ChronelScheduled;

/**
 * Publishes an immutable list of available quarterly exports every ten seconds.
 */
@RestController
@Profile({"pools", "single"})
class ExportIndex {
    private final QuarterlyExports exports;
    private volatile List<Integer> published = List.of();

    /**
     * Reads the files generated on the shared finance pool.
     *
     * @param exports source of completed quarters
     */
    ExportIndex(final QuarterlyExports exports) {
        this.exports = exports;
    }

    /**
     * Refreshes the index on the same pool the exporters select by qualifier.
     */
    @ChronelScheduled(name = "report", scheduler = "scheduledExecutor", fixedRate = "10s")
    public void publish() {
        published = exports.readyQuarters();
        JobLog.info("Report completed");
    }

    /**
     * Reads the last publication without waiting for an export.
     *
     * @return sorted quarter numbers, initially empty
     */
    @GetMapping("/exports")
    List<Integer> index() {
        return published;
    }
}
