// Oracle dialect (plan §3.2). JDBC driver: testImplementation only.
// Oracle container tests run under the manual `-PoracleTests` profile (plan §8).
dependencies {
    implementation(project(":kwombo-core"))
    implementation(project(":kwombo-model"))

    testImplementation(project(":kwombo-testkit"))
    testImplementation(libs.oracle.driver)
    testRuntimeOnly(libs.slf4j.simple)
}