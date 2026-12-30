# kwombo — обзор проекта

Курсовая работа. Java-библиотека (+ отдельный CLI jar), которая читает схему БД через
JDBC metadata, строит граф FK-зависимостей и генерирует консистентные тестовые данные
с учётом NOT NULL / UNIQUE / CHECK — как SQL-скрипт или прямым выполнением.
Интеграция с Flyway / Liquibase. СУБД: PostgreSQL, MySQL 8.0.16+, Oracle 21c+/23ai.

- GitHub: `Markellowww/kwombo` (корневой каталог локально — `dbfaker`).
- Базовый пакет: `io.github.markellowww.kwombo`.
- Одобренная архитектура: `docs/tasks/ARCH-001/plan.md` (вариант A: ядро одним модулем + отдельные диалекты/адаптеры).
- Конвенции: [conventions.md](conventions.md). Уроки: [lessons.md](lessons.md) (IT-0, IT-1).

## Модули и зависимости (план §3.2; скелет — IT-0, kwombo-model реализован в IT-1)

| Модуль | Назначение | Разрешённые зависимости |
|---|---|---|
| `kwombo-model` | Чистый домен: 7 records (`TableRef`, `CheckConstraint`, `ColumnMeta`, `ForeignKeyMeta`, `UniqueConstraintMeta`, `TableMeta`, `SchemaModel`) | Только JDK |
| `kwombo-core` | Конвейер: introspection → graph → generation → plan → export → api (фасад) + SPI | model (api), datafaker + slf4j-api (implementation). НЕ зависит от диалектов/адаптеров/драйверов/Spring |
| `kwombo-dialect-postgres` | PG-диалект + CHECK-ридер (SPI) | core, model; PG-драйвер только testImplementation |
| `kwombo-dialect-mysql` | MySQL-диалект + CHECK-ридер (SPI) | core, model; драйвер только testImplementation |
| `kwombo-dialect-oracle` | Oracle-диалект + CHECK-ридер (SPI) | core, model; ojdbc только testImplementation |
| `kwombo-adapter-flyway` | AFTER_MIGRATE callback | core, model; flyway-core compileOnly |
| `kwombo-adapter-liquibase` | Explicit runner `migrateAndPrepare(...)` | core, model; liquibase-core compileOnly |
| `kwombo-cli` | picocli CLI, shadow fat-jar `kwombo-cli-all.jar`, вход `io.github.markellowww.kwombo.cli.Main` (класс появится в IT-12) | core + 3 диалекта; драйверы runtimeOnly |
| `kwombo-testkit` | Фикстуры SchemaModel, DDL-песочница, Testcontainers-хелперы | model, junit, testcontainers — БЕЗ core (иначе цикл core:test → testkit → core) |

`kwombo-web` (Spring Boot UI) — будущий модуль, НЕ создан.

Ключевые правила: core не знает о конкретных диалектах — обнаружение через
`ServiceLoader` (`META-INF/services/io.github.markellowww.kwombo.core.spi.SqlDialect`);
диалекты не зависят друг от друга; адаптеры не зависят от диалектов;
JDBC-драйверы не транзитивны наружу (кроме cli fat-jar); исполняемый артефакт собирает только cli.
Границы пакетов core будут проверяться ArchUnit-тестом (IT-7).

## Публичный API (контракт из плана §5, реализация — IT-7+)

Фасад `core.api.TestDataGenerator`:
- `from(Connection, String schemaName)` — introspect + graph + dialect;
- `listTables()`, `describeTable(TableRef)`, `forTable(TableRef)` → `GenerationRequestBuilder`.

`GenerationRequestBuilder`: `rowCount`, `skipNullableForeignKeys`, `preferDefaultsOverGeneration`,
`parentRowStrategy` (ONE_SHARED / ONE_PER_CHILD), `wrapInDeferredTransaction`,
`overrideColumn`, `seed` → `toSqlScript()` или `executeDirectly()` (`ExecutionResult`).

`GenerationPolicy` — record в `core.spi` (+ `defaults()`), включает `randomSeed`.
SPI: `SqlDialect`, `CheckConstraintReader`, `ValueGenerator`, `SchemaIntrospector`, `InsertExecutor`.
Нерешаемый non-nullable цикл → `UnresolvableCycleException`.

CLI (после IT-12): `kwombo list | generate | interactive`; пароль только через
`--password-env`/interactive-ввод, не через argv; exit codes 0/1/2/3.

## Что реально есть на HEAD (после merge IT-1)

- **kwombo-model реализован (IT-1)**: 7 records в `kwombo-model/src/main/java/io/github/markellowww/kwombo/model/`,
  точно по Домен.md, immutable (`List.copyOf`/`Map.copyOf` в компактных конструкторах,
  `Objects.requireNonNull` на обязательных полях). Ключевые методы:
  `TableMeta.columnByName(String)` → `IllegalArgumentException` при отсутствии (сообщение с именем колонки и таблицы);
  `ForeignKeyMeta.isNullable(TableMeta)` → true только если ВСЕ sourceColumns nullable;
  `SchemaModel.get(TableRef)` → null при отсутствии ref (контракт Домен.md).
  Nullable по смыслу домена: `ColumnMeta.nativeTypeName`, `ColumnMeta.defaultValueExpr` (см. conventions.md).
  Тесты модуля: `DomainModelTest` (13, AC-3/AC-4) + `DomainModelEdgeCasesTest` (27, границы/null-guards/
  защитные копии/value-semantics/параллельные чтения) + smoke (1) = 41, без БД.
- Остальные 8 модулей — Gradle-скелет: `package-info.java` + smoke unit-тест в каждом; бизнес-логики нет.
- `kwombo-testkit`: `SandboxScripts` (`src/main/java/.../testkit/SandboxScripts.java`) — загрузка DDL с classpath;
  DDL-песочница `kwombo-testkit/src/main/resources/sandbox-{postgres,mysql,oracle}.sql`
  (11 таблиц: составной FK, self-ref, циклы nullable/required, UNIQUE одиночный/составной, CHECK, identity, DEFAULT).
  Замыкающие FK циклов — через ALTER TABLE; у required-пары PG/Oracle — DEFERRABLE INITIALLY IMMEDIATE.
- Тесты testkit: `SandboxScriptsTest` (15 unit), `PostgresSandboxIT` (10 integration, Testcontainers `postgres:16-alpine`).
  Всего на HEAD: **63 unit-теста**, 0 failures (model 41 + testkit 15 + 7 smoke остальных модулей; отчёт тестировщика IT-1).
- CI `.github/workflows/build.yml`: job `unit` (без Docker) + job `integration` (Docker, `--info`, шаг docker info).

## Статус итераций

| Итерация | Содержание | Статус |
|---|---|---|
| IT-0 | Gradle-скелет + testkit DDL + CI | **done** (PR #1 смержен, merge-коммит `2588713`) |
| IT-1 | Доменная модель (7 records в kwombo-model, immutable) | **done** (PR #2 смержен, merge-коммит `d3fc7a9`; AC-3/AC-4 PASS, 63 теста всего) |
| IT-2 | Introspection + PostgreSQL CHECK, SPI диалектов | pending |
| IT-3 | DependencyGraph (циклы, self-ref, deferred) | pending |
| IT-4 | Генерация значений (registry, uniqueness, CHECK-parser) | pending |
| IT-5 | InsertPlanner (DeferredUpdate, PendingGeneratedValue) | pending |
| IT-6 | Export (SqlScriptExporter / JdbcDirectExecutor) | pending |
| IT-7 | Публичный API + e2e + ArchUnit | pending |
| IT-8 | MySQL-диалект | pending |
| IT-9 | Oracle-диалект | pending |
| IT-10 | Flyway-адаптер | pending |
| IT-11 | Liquibase-адаптер | pending |
| IT-12 | CLI | pending |
| IT-13 | Стабилизация, нагрузка 10k строк, документация | pending |

Критерии приёмки AC-1…AC-42 — в плане §7. Отчёты:
IT-0 — `docs/tasks/ARCH-001/it0-report.md`, `it0-test-report.md`;
IT-1 — `it1-report.md`, `it1-test-report.md`.

Отложено на следующие итерации (ревью/тестировщик IT-1):
- IT-2: инвариант непустых `sourceColumns`/`targetColumns` FK и равенство их длин — решением архитектора
  (в IT-1 вырожденные входы осознанно не валидируются, поведение закреплено тестами).
- IT-3/IT-5: детерминированный обход `SchemaModel.tables` — `Map.copyOf` не гарантирует порядок
  итерации; важно для воспроизводимости seed (AC-18).

---
Последний проиндексированный коммит: `d3fc7a96490553c22b0e49ccfcf2c1d33cfabb42`
(merge PR #2, IT-1; ветка main). Следующее обновление KB — по `git diff d3fc7a9..HEAD`.