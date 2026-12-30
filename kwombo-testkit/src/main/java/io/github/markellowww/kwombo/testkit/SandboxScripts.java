package io.github.markellowww.kwombo.testkit;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * Access to the sandbox DDL scripts shipped in {@code src/main/resources} (plan §6).
 *
 * <p>Scripts are plain SQL with {@code ;} statement separators and {@code --} comments,
 * so they can be executed statement-by-statement on a fresh Testcontainers database.
 */
public final class SandboxScripts {

    private SandboxScripts() {
    }

    /** Loads the sandbox DDL for the given database id: {@code postgres}, {@code mysql} or {@code oracle}. */
    public static String load(String databaseId) {
        String resource = "/sandbox-" + databaseId + ".sql";
        try (InputStream in = SandboxScripts.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalArgumentException("Sandbox DDL not found on classpath: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read " + resource, e);
        }
    }
}