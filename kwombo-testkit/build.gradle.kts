// Test fixtures: SchemaModel builders + sandbox DDL + Testcontainers helpers (plan §3.2).
// Deliberately NO dependency on kwombo-core (avoids core:test -> testkit -> core cycle).
dependencies {
    api(project(":kwombo-model"))
    api(platform(libs.junit.bom))
    api(libs.junit.jupiter)
    api(platform(libs.testcontainers.bom))
    api(libs.testcontainers.junit.jupiter)
    api(libs.testcontainers.postgresql)
    api(libs.testcontainers.mysql)

    // PG driver for PostgresSandboxIT (test scope only — testkit main stays driver-free, plan §3.2).
    testImplementation(libs.postgresql.driver)

    // SLF4J 2.x on every testkit test classpath (review M-5 + CI fix, cycle 2):
    // testcontainers transitively brings slf4j-api 1.7.36 with NO binding -> NOP logger
    // swallowed all Testcontainers docker-discovery diagnostics ("Could not find a valid
    // Docker environment" with no explanation in CI). The platform/constraint pins the
    // API to the catalog version (2.0.17) and slf4j-simple provides a real binding.
    // testRuntimeOnly (not plain api) so consumers' unit tests stay binding-agnostic.
    testRuntimeOnly(platform(libs.slf4j.api))
    testRuntimeOnly(libs.slf4j.simple)
}