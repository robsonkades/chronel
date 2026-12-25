package io.github.robsonkades.chronel.demo.examples.schedulers;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Serves the CSV files created by the quarterly export tasks. */
@RestController
@Profile({"pools", "single"})
class ExportController {
    private final QuarterlyExports exports;

    /**
     * Reads completed CSV files from the local export store.
     *
     * @param exports producer of the quarterly files
     */
    ExportController(final QuarterlyExports exports) {
        this.exports = exports;
    }

    /**
     * Downloads the requested file as an attachment.
     *
     * @param quarter quarter number from 1 to 4
     * @return the CSV for that quarter of 2025
     * @throws ResponseStatusException with HTTP 404 if the file is unavailable
     */
    @GetMapping(value = "/exports/{quarter}.csv", produces = "text/csv")
    ResponseEntity<String> download(@PathVariable final int quarter) {
        final var file = exports.file(quarter);
        if (file == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=invoices-2025-Q" + quarter + ".csv")
                .body(file);
    }
}
