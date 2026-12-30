// Pipeline + public API + SPI (plan §3.2).
dependencies {
    api(project(":kwombo-model"))
    implementation(libs.datafaker)
    implementation(libs.slf4j.api)

    testImplementation(project(":kwombo-testkit"))
    testImplementation(libs.archunit.junit5)
    testRuntimeOnly(libs.slf4j.simple)
}