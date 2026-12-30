// PostgreSQL dialect (plan §3.2). JDBC driver: testImplementation only.
dependencies {
    implementation(project(":kwombo-core"))
    implementation(project(":kwombo-model"))

    testImplementation(project(":kwombo-testkit"))
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.postgresql.driver)
    testRuntimeOnly(libs.slf4j.simple)
}