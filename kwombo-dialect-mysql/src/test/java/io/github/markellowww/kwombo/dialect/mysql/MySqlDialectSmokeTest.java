package io.github.markellowww.kwombo.dialect.mysql;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/** IT-0 smoke test: MySQL driver present in test scope only. Dialect tests arrive in IT-8. */
class MySqlDialectSmokeTest {

    @Test
    void mysqlDriverIsOnTestClasspath() {
        assertDoesNotThrow(() -> Class.forName("com.mysql.cj.jdbc.Driver"));
    }
}