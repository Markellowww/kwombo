package io.github.markellowww.kwombo.cli;

import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** IT-0 smoke test: picocli wiring. Real commands arrive in IT-12. */
class CliModuleSmokeTest {

    @CommandLine.Command(name = "probe")
    private static final class ProbeCommand implements Runnable {
        @Override
        public void run() {
            // no-op: real commands arrive in IT-12
        }
    }

    @Test
    void picocliParsesArguments() {
        int exitCode = new CommandLine(new ProbeCommand()).execute();
        assertEquals(0, exitCode);
    }
}