package io.github.markellowww.kwombo.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** IT-0 smoke test: module compiles and JUnit 5 runs. Domain records arrive in IT-1. */
class ModelModuleSmokeTest {

    @Test
    void recordsAreSupportedOnToolchain() {
        record Probe(String name) { }
        assertEquals("kwombo-model", new Probe("kwombo-model").name());
    }
}