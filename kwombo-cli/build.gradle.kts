// CLI (plan §3.2): core + all three dialects, drivers runtimeOnly, picocli, shadow fat-jar.
plugins {
    application
    alias(libs.plugins.shadow)
}

dependencies {
    implementation(project(":kwombo-core"))
    implementation(project(":kwombo-dialect-postgres"))
    implementation(project(":kwombo-dialect-mysql"))
    implementation(project(":kwombo-dialect-oracle"))
    implementation(libs.picocli)

    runtimeOnly(libs.postgresql.driver)
    runtimeOnly(libs.mysql.driver)
    runtimeOnly(libs.oracle.driver)
    runtimeOnly(libs.slf4j.simple)
}

application {
    mainClass.set("io.github.markellowww.kwombo.cli.Main")
}

tasks.shadowJar {
    archiveBaseName.set("kwombo-cli")
    archiveClassifier.set("all")
    archiveVersion.set("")
    mergeServiceFiles()
}