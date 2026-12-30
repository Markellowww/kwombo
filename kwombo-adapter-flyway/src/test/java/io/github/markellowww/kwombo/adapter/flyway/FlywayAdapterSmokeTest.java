package io.github.markellowww.kwombo.adapter.flyway;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/** IT-0 smoke test: flyway-core available at test scope (compileOnly in main). Tests arrive in IT-10. */
class FlywayAdapterSmokeTest {

    @Test
    void flywayIsOnTestClasspath() {
        assertDoesNotThrow(() -> Class.forName("org.flywaydb.core.Flyway"));
    }
}