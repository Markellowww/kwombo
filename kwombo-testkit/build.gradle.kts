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
}