plugins {
    java
    alias(libs.plugins.shadow) apply false
}

allprojects {
    group = "io.github.markellowww"
    version = "0.1.0-SNAPSHOT"

    repositories {
        mavenCentral()
    }
}

// Version catalog accessor is not generated inside subprojects {} blocks; capture it here.
val catalog = libs

subprojects {
    apply(plugin = "java-library")

    configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(17))
        }
    }

    dependencies {
        "testImplementation"(platform(catalog.junit.bom))
        "testImplementation"(catalog.junit.jupiter)
        "testRuntimeOnly"(catalog.junit.platform.launcher)
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }

    // Unit tests only: `build` must work without Docker (plan §8).
    tasks.named<Test>("test") {
        useJUnitPlatform {
            excludeTags("integration", "oracle")
        }
    }

    val sourceSets = extensions.getByType<SourceSetContainer>()

    // Integration tests (Testcontainers): JUnit tag "integration", run explicitly.
    tasks.register<Test>("integrationTest") {
        group = "verification"
        description = "Runs integration tests (JUnit tag 'integration', requires Docker)."
        testClassesDirs = sourceSets["test"].output.classesDirs
        classpath = sourceSets["test"].runtimeClasspath
        useJUnitPlatform {
            includeTags("integration")
            excludeTags("oracle")
        }
        shouldRunAfter(tasks.named("test"))
    }

    // Oracle container tests: heavy image, manual profile `-PoracleTests` (plan §8).
    tasks.register<Test>("oracleTest") {
        group = "verification"
        description = "Runs Oracle container tests (JUnit tag 'oracle', requires Docker)."
        testClassesDirs = sourceSets["test"].output.classesDirs
        classpath = sourceSets["test"].runtimeClasspath
        useJUnitPlatform {
            includeTags("oracle")
        }
        shouldRunAfter(tasks.named("integrationTest"))
        onlyIf { project.hasProperty("oracleTests") }
    }
}