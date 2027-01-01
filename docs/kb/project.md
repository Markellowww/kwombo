# kwombo — обзор проекта

Курсовая работа. Java-библиотека (+ отдельный CLI jar), которая читает схему БД через
JDBC metadata, строит граф FK-зависимостей и генерирует консистентные тестовые данные
с учётом NOT NULL / UNIQUE / CHECK — как SQL-скрипт или прямым выполнением.
Интеграция с Flyway / Liquibase. СУБД: PostgreSQL, MySQL 8.0.16+, Oracle 21c+/23ai.

- GitHub: `Markellowww/kwombo` (корневой каталог локально — `dbfaker`).
- Базовый пакет: `io.github.markellowww.kwombo`.
- Одобренная архитектура: `docs/tasks/ARCH-001/plan.md` (вариант A: ядро одним модулем + отдельные диалекты/адаптеры).
- Конвенции: [conventions.md](conventions.md). Уроки: [lessons.md](lessons.md) (IT-0…IT-3).

## Модули и зависимости (план §3.2; скелет — IT-0; model — IT-1; core.spi/core.introspection + dialect-postgres — IT-2; core.graph + generation-SPI — IT-3)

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
`ServiceLoader` (`META-INF/services/io.github.markellowww.kwombo.core.spi.SqlDialect`, реализовано в IT-2:
`DialectRegistry.resolve(Connection)` → первый `supports == true`, иначе `GenericDialect` + WARN);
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

`GenerationPolicy` — record в `core.spi` (+ `defaults()`), включает `randomSeed` (nullable Long).
SPI: `SqlDialect`, `CheckConstraintReader`, `ValueGenerator`, `SchemaIntrospector`, `InsertExecutor`.
Реализовано в IT-2: `SqlDialect` (полный контракт §4.1; последние 4 метода — default, переопределяются
диалектами в IT-6+), `CheckConstraintReader`; `SchemaIntrospector` живёт в `core.introspection`
(интерфейс там же, не в spi). Реализовано в IT-3: `GenerationPolicy`, `ParentRowStrategy`,
`ValueGenerator`, `GenerationContext`; `InsertExecutor` — ещё нет (IT-6).
Нерешаемый non-nullable цикл → `UnresolvableCycleException` (реализовано в IT-3).

CLI (после IT-12): `kwombo list | generate | interactive`; пароль только через
`--password-env`/interactive-ввод, не через argv; exit codes 0/1/2/3.

## Что реально есть на HEAD (после merge IT-3)

- **kwombo-model реализован (IT-1)**: 7 records в `kwombo-model/src/main/java/io/github/markellowww/kwombo/model/`,
  точно по Домен.md, immutable (`List.copyOf`/`Map.copyOf` в компактных конструкторах,
  `Objects.requireNonNull` на обязательных полях). Ключевые методы:
  `TableMeta.columnByName(String)` → `IllegalArgumentException` при отсутствии (сообщение с именем колонки и таблицы);
  `ForeignKeyMeta.isNullable(TableMeta)` → true только если ВСЕ sourceColumns nullable;
  `SchemaModel.get(TableRef)` → null при отсутствии ref (контракт Домен.md).
  Nullable по смыслу домена: `ColumnMeta.nativeTypeName`, `ColumnMeta.defaultValueExpr` (см. conventions.md).
  Тесты модуля: `DomainModelTest` (13) + `DomainModelEdgeCasesTest` (27) + smoke (1) = 41, без БД.
- **core.spi реализован (IT-2)**, `kwombo-core/src/main/java/.../core/spi/`:
  `SqlDialect` (id/supports/checkConstraintReader/quoteIdentifier/formatLiteral + default
  supportsMultiRowValues/deferredSupport/begin-endDeferredStatements; enum `DeferredConstraintSupport`
  NONE/DEFERRABLE_ONLY/SESSION_SWITCH — вложен в SqlDialect);
  `CheckConstraintReader.read(Connection, TableRef)`; `NoOpCheckConstraintReader` (INSTANCE, пустой список + WARN);
  `GenericDialect` (INSTANCE, ANSI-литералы, quoting `"..."`, supports=false — только fallback,
  в META-INF/services НЕ зарегистрирован); `DialectRegistry` (ServiceLoader + конструктор с явным
  списком для тестов/embedded).
- **core.spi дополнен (IT-3)**, там же:
  `GenerationPolicy` — record ровно по §5.1 (`skipNullableForeignKeys`, `preferDefaultsOverGeneration`,
  `wrapInDeferredTransaction`, `parentRowStrategy`, `columnOverrides Map<String,ValueGenerator>`,
  `randomSeed Long` nullable; `defaults()` = false/false/false/ONE_SHARED/пустые overrides/null seed;
  `Map.copyOf` + requireNonNull); `ParentRowStrategy` — enum ONE_SHARED / ONE_PER_CHILD;
  `ValueGenerator` — `@FunctionalInterface generate(ColumnMeta, GenerationContext): Object`;
  `GenerationContext` — минимальный контракт: `currentRowValues()` (детерминированный порядок — урок №7)
  + `uniquenessTracker()`; вложенный интерфейс `UniquenessTracker` (`isUnique`/`register`), заглушка допустима,
  реальная реализация и seed-aware random — IT-4.
- **core.graph реализован (IT-3)**, `kwombo-core/src/main/java/.../core/graph/`:
  `DependencyGraph` — `from(SchemaModel)`, `findCycles()` (DFS white/gray/black, циклы по обратным рёбрам,
  не полный набор элементарных; self-ref = цикл из одной таблицы; канонизация + дедуп + сортировка),
  `resolveInsertOrder(TableRef, GenerationPolicy)` — трёхфазный алгоритм:
  (1) self-ref всегда deferred; skipNullableForeignKeys → nullable-ребро удаляется; FK вне схемы:
  NOT NULL → IllegalStateException fail-fast (constraint + schema.table в сообщении), nullable → ребро
  молча удаляется без deferred, независимо от skip;
  (2) итеративный разрыв циклов: кандидат — min(FK_ORDER) среди ЖИВЫХ параллельных рёбер хопа
  (`cycleEdges(cycle, removed)` фильтрует удалённые), первое nullable → deferred; без nullable →
  `UnresolvableCycleException`, либо wrap=true → первое ребро deferred (DEFERRABLE-проверка — IT-6);
  прогресс-инвариант `if (!removed.add(toDefer)) throw IllegalStateException` (BLOCKER-1, урок №17);
  (3) post-order DFS по ациклическому остатку; отрезанные участники цикла досеиваются (нужны для UPDATE).
  «target последний» — только для ациклического случая. Публичные компараторы `TABLE_ORDER`/`FK_ORDER`,
  все обходы детерминированы (урок №7), `Map.copyOf` только для lookup.
  `InsertOrderResult` — record (order, deferred), `List.copyOf`; `DeferredFk` — record (table=владелец FK, fk);
  `UnresolvableCycleException` — RuntimeException, сообщение: таблицы + живые constraint-имена цикла + подсказка.
- **core.introspection реализован (IT-2)**, `kwombo-core/src/main/java/.../core/introspection/`:
  `SchemaIntrospector` (интерфейс `introspect(Connection, String schemaName)`, null → `Connection.getSchema()`);
  `JdbcSchemaIntrospector` — getTables/getColumns с LIKE-экранированием (`getSearchStringEscape` +
  exact post-filter, урок №10), PK/FK по KEY_SEQ, null FK_NAME → синтетическое имя `fk_<src>_<tgt>_<col>` (R8),
  UNIQUE через getIndexInfo (PK-индекс и statistic-строки исключены), CHECK через диалект,
  зеркальные incomingFks (те же instance), детерминированная сортировка имён (урок №7),
  инвариант FK в `buildForeignKey` (урок №8: пустые/разнодлинные/null-списки → IllegalStateException);
  `CheckColumnAttribution` (package-private) — минимальная атрибуция CHECK: сравнение/BETWEEN/IN/
  PG-формы `= ANY (ARRAY[...])` и AND-конъюнкты одной колонки; RHS только литералы (`LITERAL_ELEMENT`);
  multi-column/OR/функции → null + WARN со списком имён. Полный `SimpleCheckParser` — IT-4.
- **kwombo-dialect-postgres реализован (IT-2)**, `kwombo-dialect-postgres/src/main/java/.../dialect/postgres/`:
  `PostgresDialect` (supports по productName, DEFERRABLE_ONLY, `SET CONSTRAINTS ALL DEFERRED/IMMEDIATE`);
  `PostgresCheckConstraintReader` — `pg_constraint contype='c'` + `pg_get_constraintdef`,
  join pg_class и pg_namespace с фильтром схемы (§4.2, PreparedStatement); contype='n' не попадает.
  Регистрация SPI в `META-INF/services/io.github.markellowww.kwombo.core.spi.SqlDialect`.
- Остальные модули (generation/plan/export/api в core; mysql/oracle-диалекты, адаптеры, cli) —
  Gradle-скелет: `package-info.java` + smoke unit-тест; бизнес-логики нет.
- `kwombo-testkit`: `SandboxScripts` (`src/main/java/.../testkit/SandboxScripts.java`) — загрузка DDL с classpath;
  DDL-песочница `kwombo-testkit/src/main/resources/sandbox-{postgres,mysql,oracle}.sql`
  (11 таблиц, 44 колонки: составной FK, self-ref, циклы nullable/required, UNIQUE одиночный/составной, CHECK, identity, DEFAULT).
  Замыкающие FK циклов — через ALTER TABLE; у required-пары PG/Oracle — DEFERRABLE INITIALLY IMMEDIATE.
  **`SchemaFixtures` (IT-3)** — чистые SchemaModel-фикстуры без БД (только model):
  `linearChain()`, `selfReference()`, `nullableCycle()`, `requiredCycle()`, `mixedCycle()` (a→b nullable,
  b→a NOT NULL), `nullableFkOutsideSchema()`, `requiredFkOutsideSchema()`; билдеры
  `table()/column()/fk()/assemble()` с зеркалированием incomingFks как в introspector;
  имена таблиц/constraint'ов совпадают с DDL песочницы.
- **Тесты на HEAD: 190 (161 unit + 29 integration), 0 failures** (финальный прогон тестировщика IT-3, `98bd294`):
  model 41, core 94 (introspection/spi IT-2: 50; graph IT-3: `DependencyGraphTest` 17 +
  `DependencyGraphEdgeCasesTest` 23; `GenerationPolicyTest` 4), dialect-postgres 6 unit (`PostgresDialectTest`),
  testkit 15 (`SandboxScriptsTest`), smoke остальных модулей 5;
  integration: `PostgresIntrospectionIT` 7 + `PostgresIntrospectionEdgeCasesIT` 12 + `PostgresSandboxIT` 10
  (Testcontainers `postgres:16-alpine`, свежая random-схема на тест). Графовых IT нет и не требуется —
  чистая логика на SchemaModel.
- CI `.github/workflows/build.yml`: job `unit` (без Docker) + job `integration` (Docker, `--info`, шаг docker info).

## Статус итераций

| Итерация | Содержание | Статус |
|---|---|---|
| IT-0 | Gradle-скелет + testkit DDL + CI | **done** (PR #1 смержен, merge-коммит `2588713`) |
| IT-1 | Доменная модель (7 records в kwombo-model, immutable) | **done** (PR #2 смержен, merge-коммит `d3fc7a9`; AC-3/AC-4 PASS, 63 теста всего) |
| IT-2 | Introspection + PostgreSQL CHECK, SPI диалектов | **done** (PR #3 смержен, merge-коммит `e8b4462`; AC-5…AC-8 PASS, 146 тестов всего) |
| IT-3 | DependencyGraph (циклы, self-ref, deferred) + generation-SPI | **done** (PR #4 смержен, merge-коммит `a321516`; AC-9…AC-13 PASS, 190 тестов всего; ревью-фикс BLOCKER-1 — hang на параллельных FK) |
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
IT-1 — `it1-report.md`, `it1-test-report.md`;
IT-2 — `it2-report.md`, `it2-test-report.md` (включают цикл ревью-фиксов F1–F5);
IT-3 — `it3-report.md`, `it3-test-report.md` (включают ревью-фикс BLOCKER-1 + MINOR-1/2/3 и повторный прогон).

Открытые задачи на следующие итерации:
- ~~IT-2: инвариант непустых FK-колонок~~ — **решено в IT-2**: валидация в
  `JdbcSchemaIntrospector.buildForeignKey` (IllegalStateException), модель не тронута.
- ~~IT-3: детерминированный обход~~ — **решено в IT-3**: `TABLE_ORDER`/`FK_ORDER` в `DependencyGraph`,
  все обходы через отсортированные структуры; **IT-5 (InsertPlanner) обязан сохранять** (AC-18, урок №7).
- IT-5/IT-6: выбор представителя хопа среди параллельных FK — консервативный min(FK_ORDER) среди живых;
  если разрешимый nullable-сиблинг не min, цикл даёт UnresolvableCycleException вместо потенциального
  успеха (безопасно, не оптимально; закреплено тестами с обеих сторон — риск №1 tester'а IT-3).
- IT-6: DEFERRABLE-проверка при wrapInDeferredTransaction — точечный запрос диалекта (план §4.3);
  учесть параллельные рёбра: ВСЕ отложенные FK хопа должны быть DEFERRABLE, иначе БД отвергнет план.
- IT-6: warnings о пропущенных nullable out-of-schema FK — сейчас ребро удаляется молча;
  surfaced-предупреждение в `ExecutionResult`.
- IT-4: `LITERAL_ELEMENT` не покрывает скобочные/typmod-касты — расширить грамматику (урок №15).
- IT-8: `splitTopLevelAnd` разломает MySQL `BETWEEN ... AND ...` (урок №16).
- testkit: strip-then-split DDL дублируется в трёх IT-классах (`applyDdl`) — общий хелпер (урок №4).

---
Последний проиндексированный коммит: `a321516`
(merge PR #4, IT-3; ветка main). Следующее обновление KB — по `git diff a321516..HEAD`.