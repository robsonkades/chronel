package io.github.robsonkades.chronel.demo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Starts the scheduling demo. The default profile uses H2 in memory and two Spring scheduler pools.
 */
@SpringBootApplication
public class DemoApplication {
    /**
     * Creates the root Spring configuration for component scanning.
     */
    public DemoApplication() {
    }

    /**
     * Starts the demo with the requested Spring profiles and property overrides.
     *
     * @param args command-line arguments passed to Spring Boot
     */
    public static void main(final String[] args) {
        SpringApplication.run(DemoApplication.class, args);
    }
}
