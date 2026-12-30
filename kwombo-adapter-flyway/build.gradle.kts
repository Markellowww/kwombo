// Flyway adapter (plan §3.2): flyway-core is compileOnly — the consumer brings the version.
dependencies {
    implementation(project(":kwombo-core"))
    implementation(project(":kwombo-model"))
    compileOnly(libs.flyway.core)

    testImplementation(libs.flyway.core)
    testImplementation(project(":kwombo-testkit"))
}