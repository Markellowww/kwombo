package io.github.markellowww.kwombo.core;

import net.datafaker.Faker;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** IT-0 smoke test: core wiring (datafaker available). Pipeline classes arrive in IT-2+. */
class CoreModuleSmokeTest {

    @Test
    void datafakerProducesValues() {
        assertFalse(new Faker().name().firstName().isBlank());
    }
}