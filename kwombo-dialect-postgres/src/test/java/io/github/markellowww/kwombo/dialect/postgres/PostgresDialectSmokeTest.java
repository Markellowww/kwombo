package io.github.markellowww.kwombo.dialect.postgres;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/** IT-0 smoke test: PG driver present in test scope only. Dialect tests arrive in IT-2. */
class PostgresDialectSmokeTest {

    @Test
    void postgresDriverIsOnTestClasspath() {
        assertDoesNotThrow(() -> Class.forName("org.postgresql.Driver"));
    }
}