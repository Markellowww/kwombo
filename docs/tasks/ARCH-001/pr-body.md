## ARCH-001 IT-0 — Gradle multi-module skeleton kwombo + sandbox DDL

Первая итерация по одобренному плану архитектуры (`docs/tasks/ARCH-001/plan.md`).

### Что внутри
- 9 Gradle-модулей (Kotlin DSL, Java 17 toolchain, Gradle 8.14.3, version catalog):
  `kwombo-model`, `kwombo-core`, `kwombo-dialect-postgres/mysql/oracle`,
  `kwombo-adapter-flyway/liquibase`, `kwombo-cli` (shadow fat-jar), `kwombo-testkit`.
- DDD-границы по §3.2 плана: model — только JDK; core не знает о диалектах (SPI);
  драйверы в диалектах только testImplementation; flyway/liquibase — compileOnly.
- DDL-песочницы `sandbox-{postgres,mysql,oracle}.sql`: составной FK, self-reference,
  циклы (nullable / non-nullable DEFERRABLE), UNIQUE одиночный/составной,
  CHECK (>=, IN, BETWEEN), автоинкременты, DEFAULT.
- CI: job `unit` (без Docker) + job `integration` (Testcontainers PG 16).
- Тест-теги: `test` / `integrationTest` / `oracleTest` (`-PoracleTests`).

### Проверки
- `gradlew clean build integrationTest` → BUILD SUCCESSFUL, **33 теста, 0 failures**
  (8 smoke + 15 unit testkit + 10 интеграционных на живом PostgreSQL).
- Reviewer: **APPROVED** (блокер B-1 — exec-бит `gradlew` — исправлен, `100755`).
- M-7 (колонка `orders.product_id` под составной FK) — акцептован человеком 2026-12-30.
- MySQL/Oracle DDL живьём не проверялись — запланировано на IT-8/IT-9.

Отчёты: `docs/tasks/ARCH-001/it0-report.md`, `it0-test-report.md`, `status.md`.

Следующая итерация: IT-1 — доменная модель (7 records в `kwombo-model`).