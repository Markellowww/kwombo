// Liquibase adapter (plan §3.2): liquibase-core is compileOnly — the consumer brings the version.
dependencies {
    implementation(project(":kwombo-core"))
    implementation(project(":kwombo-model"))
    compileOnly(libs.liquibase.core)

    testImplementation(libs.liquibase.core)
    testImplementation(project(":kwombo-testkit"))
}