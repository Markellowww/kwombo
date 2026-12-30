package io.github.markellowww.kwombo.testkit;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AC-2 (plan §7 IT-0): the PostgreSQL sandbox DDL applies to a fresh Testcontainers
 * PostgreSQL database without errors. Requires Docker — tagged {@code integration},
 * excluded from {@code build}, run via {@code gradlew integrationTest}.
 */
@Tag("integration")
@Testcontainers
class PostgresSandboxIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void sandboxDdlAppliesWithoutErrors() throws Exception {
        String ddl = SandboxScripts.load("postgres");
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            for (String sql : ddl.split(";")) {
                String trimmed = stripComments(sql);
                if (!trimmed.isBlank()) {
                    statement.execute(trimmed);
                }
            }
            try (ResultSet rs = statement.executeQuery(
                    "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public'")) {
                assertTrue(rs.next());
                // categories, products, customers, orders, order_items, employees,
                // cycle_a_nullable, cycle_b_nullable, cycle_a_required, cycle_b_required, profiles
                assertTrue(rs.getInt(1) >= 11, "expected at least 11 sandbox tables, got " + rs.getInt(1));
            }
        }
    }

    private static String stripComments(String sql) {
        StringBuilder result = new StringBuilder();
        for (String line : sql.split("\n")) {
            int comment = line.indexOf("--");
            result.append(comment >= 0 ? line.substring(0, comment) : line).append('\n');
        }
        return result.toString().trim();
    }
}