package io.github.markellowww.kwombo.adapter.liquibase;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/** IT-0 smoke test: liquibase-core available at test scope (compileOnly in main). Tests arrive in IT-11. */
class LiquibaseAdapterSmokeTest {

    @Test
    void liquibaseIsOnTestClasspath() {
        assertDoesNotThrow(() -> Class.forName("liquibase.Liquibase"));
    }
}