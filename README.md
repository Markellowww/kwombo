# kwombo

Java library (+ standalone CLI jar) that reads a database schema via JDBC metadata,
builds a foreign-key dependency graph and generates consistent test data honoring
NOT NULL / UNIQUE / CHECK constraints — as a SQL script or by direct execution.
Integrates with Flyway and Liquibase. Supported databases: PostgreSQL, MySQL 8.0.16+,
Oracle 21c+/23ai.

> Coursework project. Architecture: `docs/tasks/ARCH-001/plan.md`.
> Current state: **IT-0 skeleton** — modules are placeholders, domain logic arrives in IT-1+.

## Requirements

- JDK 17+ (Gradle toolchain targets Java 17; auto-provisioned via foojay resolver)
- Docker — only for integration tests, not for `build`

## Modules

| Module | Purpose |
|---|---|
| `kwombo-model` | Pure domain records (JDK only) |
| `kwombo-core` | Pipeline: introspection → graph → generation → planner → export → facade |
| `kwombo-dialect-postgres` | PostgreSQL dialect (SPI) |
| `kwombo-dialect-mysql` | MySQL dialect (SPI) |
| `kwombo-dialect-oracle` | Oracle dialect (SPI) |
| `kwombo-adapter-flyway` | Flyway AFTER_MIGRATE callback |
| `kwombo-adapter-liquibase` | Liquibase explicit runner |
| `kwombo-cli` | picocli CLI, shadow fat-jar `kwombo-cli-all.jar` |
| `kwombo-testkit` | SchemaModel fixtures, sandbox DDL, Testcontainers helpers |

`kwombo-web` (Spring Boot UI) is a planned future module — not created yet.

## Build

```bash
# Windows
gradlew.bat build

# Linux/macOS
./gradlew build
```

`build` compiles all modules and runs unit tests only — no Docker required.

## Tests

Unit and integration tests are separated by JUnit 5 tags + Gradle tasks:

```bash
gradlew.bat test              # unit tests (no Docker)
gradlew.bat integrationTest   # tag "integration": Testcontainers (Docker required)
gradlew.bat oracleTest -PoracleTests   # tag "oracle": heavy Oracle image, manual profile
```

The sandbox DDL scripts live in `kwombo-testkit/src/main/resources`
(`sandbox-postgres.sql`, `sandbox-mysql.sql`, `sandbox-oracle.sql`).

## CLI (after IT-12)

```bash
gradlew.bat :kwombo-cli:shadowJar
java -jar kwombo-cli/build/libs/kwombo-cli-all.jar --help
```