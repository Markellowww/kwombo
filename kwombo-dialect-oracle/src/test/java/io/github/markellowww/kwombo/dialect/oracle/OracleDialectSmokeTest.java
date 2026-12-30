package io.github.markellowww.kwombo.dialect.oracle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/** IT-0 smoke test: ojdbc11 present in test scope only. Dialect tests arrive in IT-9. */
class OracleDialectSmokeTest {

    @Test
    void oracleDriverIsOnTestClasspath() {
        assertDoesNotThrow(() -> Class.forName("oracle.jdbc.OracleDriver"));
    }
}