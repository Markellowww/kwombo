plugins {
    // Auto-provisioning of the Java 17 toolchain when no local JDK 17 is found.
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.8.0"
}

rootProject.name = "kwombo"

include(
    "kwombo-model",
    "kwombo-core",
    "kwombo-dialect-postgres",
    "kwombo-dialect-mysql",
    "kwombo-dialect-oracle",
    "kwombo-adapter-flyway",
    "kwombo-adapter-liquibase",
    "kwombo-cli",
    "kwombo-testkit",
)