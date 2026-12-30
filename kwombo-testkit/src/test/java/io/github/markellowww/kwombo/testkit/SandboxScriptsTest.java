package io.github.markellowww.kwombo.testkit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** IT-0 unit smoke test: sandbox DDL resources are packaged and loadable (no Docker needed). */
class SandboxScriptsTest {

    @Test
    void allThreeDialectScriptsArePresent() {
        for (String id : new String[]{"postgres", "mysql", "oracle"}) {
            String ddl = SandboxScripts.load(id);
            assertTrue(ddl.contains("categories"), id + ": categories table missing");
            assertTrue(ddl.contains("order_items"), id + ": order_items table missing");
            assertTrue(ddl.contains("employees"), id + ": employees table missing");
            assertTrue(ddl.contains("cycle_a"), id + ": cycle_a table missing");
            assertTrue(ddl.contains("cycle_b"), id + ": cycle_b table missing");
        }
    }

    @Test
    void unknownDatabaseIdFails() {
        assertThrows(IllegalArgumentException.class, () -> SandboxScripts.load("db2"));
    }
}