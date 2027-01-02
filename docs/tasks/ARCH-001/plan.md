# ARCH-001 — План архитектуры kwombo

Статус: ОДОБРЕН человеком 2026-12-30

Библиотека генерации консистентных тестовых данных по схеме БД:
JDBC metadata → граф FK-зависимостей → генерация с учётом NOT NULL / UNIQUE / CHECK →
SQL-скрипт или прямое выполнение. Интеграция с Flyway / Liquibase. Курсовая работа.

---

## 0. Переформулировка задачи: факты и предположения

**Факты (из task.md и вложений, проверены чтением):**
- Репозиторий пуст: только `.git` и `docs/tasks/ARCH-001/` (task.md, status.md). Кода нет,
  `docs/kb/` отсутствует — сверять по коду нечего, единственный источник истины — входные материалы.
  Похожей реализации-образца в проекте нет: стиль задаётся этим планом и records из Домен.md.
- Зафиксировано пользователем (не пересматривается): Java 17+ (records, не Kotlin — шапка roadmap
  про Kotlin устарела); Gradle multi-module с DDD-границами; библиотека + отдельный .jar;
  CLI сначала, web-ui (Spring Boot) — опциональный будущий модуль; PostgreSQL / MySQL / Oracle;
  Testcontainers для интеграционных тестов, unit — на чистых SchemaModel-фикстурах.
- Доменная модель (Домен.md) — 7 records: `TableRef`, `CheckConstraint`, `ColumnMeta`,
  `ForeignKeyMeta`, `UniqueConstraintMeta`, `TableMeta`, `SchemaModel` — принята как есть.
- Roadmap задаёт этапы 0–12 и интерфейсы: `SchemaIntrospector`, `CheckConstraintReader`,
  `ValueGenerator`, `GeneratorRegistry`, `InsertPlanner`, `InsertExecutor`,
  `TestDataGenerator`, `GenerationPolicy`, `GenerationRequestBuilder`.

**Предположения → подтверждённые решения человека (2026-12-30):**
- Проект переименован: dbfaker → **kwombo**. Базовый пакет **`io.github.markellowww.kwombo`**
  (в материалах был placeholder `com.yourpkg`). Имя корневого каталога репозитория остаётся `dbfaker`
  (переименование GitHub-репозитория человек сделает сам).
- CLI на picocli — подтверждено.
- `seed` и `wrapInDeferredTransaction` в `GenerationPolicy` — подтверждено.
- Многоколоночный `DeferredUpdate` — подтверждено.
- Минимальные версии СУБД: MySQL 8.0.16+ (CHECK через `information_schema.CHECK_CONSTRAINTS`),
  Oracle 21c+/23ai Free — подтверждено.

**Остаётся открытым (не блокирует план):**
- Версии библиотек (datafaker, testcontainers, picocli, flyway, liquibase, JDBC-драйверы, shadow plugin)
  в материалах не зафиксированы — **здесь не выдумываются**, подбираются developer'ом на IT-0
  и фиксируются в `gradle/libs.versions.toml`.

---

## 1. Цель

Спроектировать модульную архитектуру и декомпозировать реализацию на итерации IT-0…IT-13
с проверяемыми критериями готовности, по которым далее работают developer и tester.

## 2. Вне рамок

- Код приложения на этом этапе (только план).
- Полноценный SQL-expression parser для CHECK (только простые regex-паттерны: сравнения,
  BETWEEN, IN; остальное — fallback по типу + предупреждение в лог).
- Multi-column CHECK (в доменной модели `ColumnMeta.checks` — привязка к одной колонке;
  сложные выражения не атрибутируются и логируются как пропущенные).
- Web-UI (проектируем место под модуль `kwombo-web`, не реализуем).
- СУБД кроме PostgreSQL / MySQL / Oracle (для прочих — GenericDialect + NoOp-fallback).
- Каскадное удаление/очистка данных, генерация для VIEW, партиционированных таблиц,
  наследования таблиц PostgreSQL, типов-расширений (jsonb, uuid и т.п. — best effort по
  `nativeTypeName`, отдельные генераторы — направление развития).
- Изменение схем пользовательских БД (библиотека только читает metadata и вставляет данные).

---

## 3. Структура Gradle-модулей

### 3.1 Альтернативы и выбор

**Вариант A (рекомендуется): «ядро одним модулем + отдельные диалекты/адаптеры».**
`kwombo-model` (чистые records) отдельно; весь конвейер (introspection → graph → generation →
planner → export → facade) — в `kwombo-core` со строгими правилами зависимостей между пакетами
(проверяются ArchUnit-тестом); диалекты, адаптеры, CLI — отдельные модули.
- Плюсы: DDD-границы предметных областей (домен / ядро / диалекты / интеграции / presentation)
  выражены именно Gradle-модулями; внутри конвейера слои связаны плотно (planner тянет graph и
  generation, facade тянет всё) — дробление на 6 micro-модулей даёт циклические соблазны
  (policy ↔ generation ↔ graph) и накладные расходы без выгоды для курсовой.
- Минусы: границы слоёв внутри core держатся дисциплиной + ArchUnit, а не компилятором.

**Вариант B: полный DDD-сплит** — `kwombo-introspection`, `kwombo-graph`, `kwombo-generation`,
`kwombo-planner`, `kwombo-export`, `kwombo-api` отдельными модулями.
- Плюсы: границы enforced компилятором.
- Минусы: `GenerationPolicy` нужен и graph, и generation, и planner → общий модуль контрактов;
  9+ модулей вместо 5 обязательных; для курсовой это overengineering, замедляет итерации.

**Рекомендация: A.** Требование «чёткий DDD по модулям» выполнено на уровне ограниченных
контекстов; слои внутри core проверяются ArchUnit (дешевле, чем модульная фрагментация).

### 3.2 Модули и разрешённые зависимости

```
kwombo/
├── settings.gradle.kts, build.gradle.kts, gradle/libs.versions.toml
├── kwombo-model/            # чистый домен: 7 records из Домен.md. Зависимости: только JDK.
├── kwombo-core/             # конвейер + публичный API + SPI. Зависит: model (api), datafaker (implementation).
│                             #   НЕ зависит от dialect-модулей, адаптеров, JDBC-драйверов, Spring.
├── kwombo-dialect-postgres/ # зависит: core (spi), model. Драйвер PG — только testImplementation.
├── kwombo-dialect-mysql/    # зависит: core (spi), model. Драйвер MySQL — только testImplementation.
├── kwombo-dialect-oracle/   # зависит: core (spi), model. Драйвер ojdbc — только testImplementation.
├── kwombo-adapter-flyway/   # зависит: core, model; flyway-core — compileOnly (версию несёт потребитель).
├── kwombo-adapter-liquibase/# зависит: core, model; liquibase-core — compileOnly.
├── kwombo-cli/              # зависит: core + все 3 dialect-модуля; JDBC-драйверы — runtimeOnly; picocli.
│                             #   fat-jar (shadow plugin), точка входа io.github.markellowww.kwombo.cli.Main.
├── kwombo-testkit/          # тестовые фикстуры: SchemaModel-билдеры + DDL-скрипты песочницы.
│                             #   Зависит: model, junit, testcontainers (БЕЗ core — чтобы не было цикла
│                             #   core:test → testkit → core).
└── kwombo-web/              # БУДУЩИЙ (не создаём сейчас): Spring Boot UI, зависит core + dialects.
```

Правила (запреты явные):
- `model` не зависит ни от чего; никаких JDBC/DataFaker в домене (кроме `java.sql.JDBCType` — enum JDK).
- `core` не знает о конкретных диалектах: обнаружение через `ServiceLoader` (SPI).
- Диалекты не зависят друг от друга и не зависят от адаптеров/CLI.
- Адаптеры не зависят от диалектов (диалект подберётся по Connection в рантайме).
- Никто, кроме `cli` (и будущего `web`), не собирает исполняемый артефакт.
- JDBC-драйверы нигде не транзитивны наружу (кроме cli fat-jar).

### 3.3 Пакеты и ключевые классы

**kwombo-model** — `io.github.markellowww.kwombo.model`:
`TableRef`, `CheckConstraint`, `ColumnMeta`, `ForeignKeyMeta` (+ `isNullable(TableMeta)`),
`UniqueConstraintMeta`, `TableMeta` (+ `columnByName(String)`), `SchemaModel` (+ `get(TableRef)`).
Точно по Домен.md, без изменений. Списки в конструкторах оборачивать `List.copyOf` (immutable).

**kwombo-core** — `io.github.markellowww.kwombo.core.*`:

| Пакет | Классы/интерфейсы | Разрешено зависеть от |
|---|---|---|
| `core.spi` | `ValueGenerator`, `GenerationContext`, `GenerationPolicy` (record + `defaults()`), `ParentRowStrategy` (enum ONE_SHARED / ONE_PER_CHILD), `SqlDialect`, `CheckConstraintReader`, `NoOpCheckConstraintReader`, `DialectRegistry`, `GenericDialect` | model |
| `core.introspection` | `SchemaIntrospector` (интерфейс), `JdbcSchemaIntrospector` | model, spi, checks |
| `core.checks` | `CheckGrammar` (общая грамматия простых CHECK: литералы/касты, нормализация, top-level AND) | только JDK; потребители: introspection, generation |
| `core.graph` | `DependencyGraph` (`from(SchemaModel)`, `findCycles()`, `resolveInsertOrder(TableRef, GenerationPolicy)`), `InsertOrderResult`, `DeferredFk`, `UnresolvableCycleException` | model, spi |
| `core.generation` | `GeneratorRegistry`, `UniquenessTracker`, `ByTypeGenerators`, `HeuristicGenerators` (DataFaker), `SimpleCheckParser`, `CheckRange` (sealed: Range / InList) | model, spi, checks |
| `core.plan` | `InsertPlanner`, `RowValues`, `TableInsertStep`, `InsertPlan`, `DeferredUpdate`, `PendingGeneratedValue` (маркер авто-PK) | model, spi, graph, generation |
| `core.export` | `InsertExecutor` (интерфейс), `ExecutionResult`, `SqlScriptExporter`, `JdbcDirectExecutor` | model, spi, plan |
| `core.api` | `TestDataGenerator` (фасад), `GenerationRequestBuilder` | все пакеты core |

Почему `GenerationPolicy` / `ValueGenerator` в `spi`, а не в `api`: policy нужна graph, generation
и planner одновременно; размещение в нижнем пакете контрактов убирает цикл `api ↔ generation ↔ graph`
(в roadmap сигнатуры те же, меняется только пакет). ArchUnit-тест в core фиксирует таблицу выше.

**Диалекты** — `io.github.markellowww.kwombo.dialect.postgres|mysql|oracle`:
`PostgresDialect` / `MySqlDialect` / `OracleDialect` (реализуют `SqlDialect`),
`PostgresCheckConstraintReader` / `MySqlCheckConstraintReader` / `OracleCheckConstraintReader`,
регистрация `META-INF/services/io.github.markellowww.kwombo.core.spi.SqlDialect`.

**Адаптеры**:
- `io.github.markellowww.kwombo.adapter.flyway`: `TestDataFlywayCallback implements org.flywaydb.core.api.callback.Callback`
  (AFTER_MIGRATE), `TestDataGeneratorRegistry` (статический реестр, по образцу roadmap).
- `io.github.markellowww.kwombo.adapter.liquibase`: `LiquibaseTestDataRunner` (explicit-обёртка
  `migrateAndPrepare(...)`, не hook — ограничение API Liquibase, документируем в Javadoc).

**CLI** — `io.github.markellowww.kwombo.cli`: `Main`, команды `ListCommand`, `GenerateCommand`,
`InteractiveCommand` (picocli; выбор подтверждён человеком 2026-12-30, см. §10).

**testkit** — `io.github.markellowww.kwombo.testkit`: `SchemaFixtures` (билдеры SchemaModel: линейная цепочка,
self-ref, составной FK, nullable FK, цикл A↔B nullable/non-nullable), DDL-файлы песочницы
(`sandbox-postgres.sql`, `sandbox-mysql.sql`, `sandbox-oracle.sql`), `DatabaseContainers` (общие
хелперы Testcontainers).

---

## 4. Стратегия диалектов (PostgreSQL / MySQL / Oracle)

### 4.1 SPI

```java
public interface SqlDialect {
    String id();                                          // "postgresql" | "mysql" | "oracle" | "generic"
    boolean supports(DatabaseMetaData md) throws SQLException; // по getDatabaseProductName()
    CheckConstraintReader checkConstraintReader();
    String quoteIdentifier(String identifier);            // "..." PG/Oracle, `...` MySQL
    String formatLiteral(Object value, ColumnMeta column);// экранирование строк ('→''), даты ISO, NULL, boolean
    boolean supportsMultiRowValues();                     // Oracle (до 23ai) — false → построчные INSERT
    DeferredConstraintSupport deferredSupport();          // NONE | DEFERRABLE_ONLY | SESSION_SWITCH
    List<String> beginDeferredStatements(Connection c);   // statements для скрипта/сессии (см. 4.3)
    List<String> endDeferredStatements(Connection c);
}
```

`DialectRegistry.resolve(Connection)` — ServiceLoader-обход, первый `supports(...) == true`;
не найден → `GenericDialect`: ANSI-литералы, `NoOpCheckConstraintReader` (пустой список CHECK),
`deferredSupport = NONE` → non-nullable циклы всегда `UnresolvableCycleException`.
Факт использования NoOp логируется WARN и отражается в `ExecutionResult.warnings()`.

### 4.2 CHECK-ридеры (единственное место диалект-специфичного SELECT)

- **PostgreSQL**: `pg_constraint` + `pg_get_constraintdef(con.oid)`, `contype = 'c'`,
  join `pg_class` **и `pg_namespace` с фильтром по схеме** (в запросе roadmap фильтра схемы нет —
  исправляем, иначе поймаем одноимённые таблицы из чужих схем). NOT NULL в PG — `contype='n'`, не попадает.
- **MySQL 8.0.16+**: `information_schema.CHECK_CONSTRAINTS` join `TABLE_CONSTRAINTS`
  (по CONSTRAINT_SCHEMA + CONSTRAINT_NAME) с фильтром TABLE_NAME / TABLE_SCHEMA; колонка `CHECK_CLAUSE`.
  MySQL < 8.0.16: CHECK не enforced самой СУБД → NoOp + предупреждение (ограничение в отчёт).
- **Oracle**: `ALL_CONSTRAINTS` (`CONSTRAINT_TYPE='C'`, OWNER = схема) + `SEARCH_CONDITION`
  (тип LONG — читать через `ResultSet.getString`, не через LOB-API). Нюанс: Oracle создаёт
  системные CHECK вида `"COL" IS NOT NULL` — фильтровать по `GENERATED = 'USER NAME'`
  и/или regex `IS NOT NULL`, иначе задублируем NOT NULL-логику.
- **Атрибуция к колонке**: запросы возвращают CHECK уровня таблицы. `SimpleCheckParser` извлекает
  имя единственной колонки простого паттерна (`col > N`, `col BETWEEN a AND b`, `col IN (...)`)
  и кладёт `CheckConstraint` в `ColumnMeta.checks` этой колонки. Нераспознанные/многоколоночные —
  WARN-лог со списком constraint-имён (ограничение курсовой, в текст работы).

### 4.3 Циклы, deferred, отключение FK-checks

| Возможность | PostgreSQL | MySQL | Oracle |
|---|---|---|---|
| Механизм | `SET CONSTRAINTS ALL DEFERRED` в транзакции; работает только для constraint'ов, объявленных `DEFERRABLE` | `SET FOREIGN_KEY_CHECKS=0` / `=1` (сессия; в скрипт включаем оба statement) | `SET CONSTRAINTS ALL DEFERRED`; FK должен быть создан `DEFERRABLE`; массового session-switch как в MySQL нет, `ALTER TABLE ... DISABLE CONSTRAINT` — DDL, **не используем** |
| Проверка пригодности | при наличии циклов и включённом `wrapInDeferredTransaction` — точечный запрос к `pg_constraint.condeferrable` для участвующих FK; не DEFERRABLE → предупреждение + `UnresolvableCycleException` | всегда доступно (SUPER не нужен для session) | точечный запрос к `ALL_CONSTRAINTS.DEFERRABLE`; не deferrable → `UnresolvableCycleException` с текстом, какие FK мешают |
| self-ref nullable | INSERT c NULL → UPDATE (без спецрежимов, все СУБД) | то же | то же |

Важно: в доменной модели (зафиксирована) нет поля deferrable у `ForeignKeyMeta`, поэтому проверка
deferrable выполняется **диалектом в момент экспорта/исполнения**, а не при introspection.
Поведение по умолчанию без спецрежимов: non-nullable цикл → `UnresolvableCycleException`
(список таблиц и FK в сообщении). `wrapInDeferredTransaction` — opt-in флаг `GenerationPolicy`
(расширение относительно roadmap, где это «продвинутая опция»).

### 4.4 Автоинкрементные PK: две стратегии по режиму исполнения

Проблема roadmap: при direct-исполнении авто-PK известен только после INSERT, а FK детей
подставляются планировщиком заранее.

- **SqlScriptExporter (скрипт)**: планировщик генерирует **явные значения PK** и включает
  автоинкрементную колонку в INSERT. PG (serial/identity BY DEFAULT), MySQL (AUTO_INCREMENT),
  Oracle (identity BY DEFAULT, sequence) явные значения принимают. Ограничение: Oracle
  `GENERATED ALWAYS AS IDENTITY` явное значение отвергнет → детект по `IDENTITY_COLUMN`/`GENERATION_TYPE`
  в introspection, понятная ошибка с рекомендацией direct-режима. Скрипт самодостаточен и переносим.
- **JdbcDirectExecutor (прямое выполнение)**: авто-PK помечается маркером `PendingGeneratedValue`;
  executor вставляет родителя c `Statement.RETURN_GENERATED_KEYS`, читает `getGeneratedKeys()`,
  подставляет реальные ключи в FK детей **до** их batch-insert, затем deferred UPDATEs.
  Oracle-нюанс: ojdbc требует `prepareStatement(sql, new String[]{pkColumn})`; при отказе драйвера —
  fallback: предварительно взять `sequence.NEXTVAL` (если имя последовательности читаемо из metadata)
  и вставить явно. Риск зафиксирован в §9.

Рекомендация: обе стратегии (разные режимы — разные требования), это не альтернативы «или-или».

---

## 5. Контракт публичного API

### 5.1 Фасад библиотеки (модуль kwombo-core, пакет core.api)

```java
public final class TestDataGenerator {
    public static TestDataGenerator from(Connection connection, String schemaName); // introspect + graph + dialect
    public List<TableRef> listTables();
    public TableMeta describeTable(TableRef table);          // для CLI/будущего web
    public GenerationRequestBuilder forTable(TableRef table);
}

public final class GenerationRequestBuilder {
    public GenerationRequestBuilder rowCount(int n);
    public GenerationRequestBuilder skipNullableForeignKeys(boolean v);
    public GenerationRequestBuilder preferDefaultsOverGeneration(boolean v);
    public GenerationRequestBuilder parentRowStrategy(ParentRowStrategy s);
    public GenerationRequestBuilder wrapInDeferredTransaction(boolean v);
    public GenerationRequestBuilder overrideColumn(String column, ValueGenerator gen); // колонка целевой таблицы
    public GenerationRequestBuilder seed(long seed);          // детерминизм для тестов/демо (расширение)
    public String toSqlScript();
    public ExecutionResult executeDirectly();
}

public record GenerationPolicy(
    boolean skipNullableForeignKeys,
    boolean preferDefaultsOverGeneration,
    boolean wrapInDeferredTransaction,
    ParentRowStrategy parentRowStrategy,
    Map<String, ValueGenerator> columnOverrides,
    Long randomSeed
) { public static GenerationPolicy defaults(); }
```

Отклонения от roadmap-эскизов (осознанные, зафиксировать в ревью):
1. `DeferredUpdate` в roadmap одноколоночный (`String fkColumn`) — не покрывает составные FK.
   Предлагаем: `record DeferredUpdate(TableRef table, Map<String,Object> rowPk, List<String> fkColumns, List<Object> targetValues)`.
2. `overrideColumn(String, ...)` — ключ по имени колонки **целевой таблицы** (как в roadmap);
   кросс-табличные overrides — направление развития (потребует ключа TableRef+column).
3. `seed` и `wrapInDeferredTransaction` — добавлены (детерминизм тестов; opt-in циклы из roadmap).

### 5.2 SPI (стабилен для диалектов)

`SchemaIntrospector.introspect(Connection, String schemaName): SchemaModel`;
`CheckConstraintReader.read(Connection, TableRef): List<CheckConstraint>`;
`ValueGenerator.generate(ColumnMeta, GenerationContext): Object`;
`InsertExecutor.execute(InsertPlan, SchemaModel): ExecutionResult`;
`SqlDialect` — см. §4.1. `ExecutionResult`: число вставленных строк по таблицам, warnings (NoOp CHECK,
пропущенные сложные CHECK, не-deferrable FK), длительность.

### 5.3 CLI (точка входа `io.github.markellowww.kwombo.cli.Main`, fat-jar `kwombo-cli-all.jar`)

```
kwombo list      --url <jdbc> --user <u> [--password-env NAME] --schema <s>
kwombo generate  --url <jdbc> --user <u> [--password-env NAME] --schema <s>
                  --table <t> --rows <n> [--out <file.sql>] [--execute]
                  [--skip-nullable-fks] [--prefer-defaults] [--deferred] [--seed <n>]
kwombo interactive   # режим по roadmap: список таблиц с номерами → выбор → SQL в консоль/файл
```

Пароль — только через переменную окружения/interactive-ввод, не через argv (не попадает в историю shell).
Exit codes: `0` успех; `1` ошибка генерации/исполнения (в stderr — таблица и шаг); `2` ошибка аргументов;
`3` UnresolvableCycleException. `--out` и `--execute` взаимоисключающи.

---

## 6. Изменения БД

- Продуктивных схем библиотека **не меняет**: читает metadata/системные каталоги, выполняет только
  INSERT/UPDATE сгенерированного плана (direct-режим, в транзакции с rollback при ошибке).
- Тестовая схема-песочница (только в Testcontainers, живёт в `kwombo-testkit/resources`):
  `categories`, `products`, `customers`, `orders` (FK → customers), `order_items`
  (составной FK → orders+products), `employees` (self-ref `manager_id`), пара таблиц `cycle_a` / `cycle_b`
  (nullable и non-nullable варианты), таблица с UNIQUE (одиночным и составным), CHECK
  (`age >= 18`, `status IN (...)`, `BETWEEN`), SERIAL/AUTO_INCREMENT/IDENTITY PK, DEFAULT-колонки.
  Три DDL-варианта: postgres / mysql / oracle (диалектные отличия типов и identity).

---

## 7. Шаги реализации (итерации) и критерии приёмки

Каждая итерация — отдельная ветка `feature/ARCH-001-it<N>-<slug>`, отдельный PR, проверяема независимо.
Соответствие roadmap: IT-0↔этап0, IT-1↔1, IT-2↔2, IT-3↔3, IT-4↔4, IT-5↔5, IT-6↔6, IT-7↔7,
IT-8/9 — расширение этапа 2/6 на MySQL/Oracle, IT-10↔8, IT-11↔9, IT-12↔11, IT-13↔10+12(частично).

### IT-0 — Скелет Gradle + testkit DDL
Шаги: settings/build-скрипты, `libs.versions.toml` (версии подобрать и зафиксировать), Java 17 toolchain,
модули-пустышки по §3.2, testkit с DDL песочницы, CI (сборка + unit; интеграционные — отдельный job с Docker).
- **AC-1**: дано чистый checkout, когда `./gradlew build`, тогда все модули собираются, unit-заглушки зелёные.
- **AC-2**: дано DDL песочницы, когда накатить его на Testcontainers PostgreSQL, тогда схема создаётся без ошибок.

### IT-1 — Доменная модель (kwombo-model)
Шаги: 7 records по Домен.md, `List.copyOf`, unit-тесты `columnByName` / `isNullable` / `SchemaModel.get`.
- **AC-3**: дано вручную собранный TableMeta, когда `columnByName("missing")`, тогда исключение; когда имя есть — та самая колонка.
- **AC-4**: дано составной FK, когда одна из колонок NOT NULL, тогда `isNullable(...) == false`; все nullable → true.

### IT-2 — Introspection + PostgreSQL CHECK (core.introspection, core.spi, dialect-postgres)
Шаги: `JdbcSchemaIntrospector` (tables/columns/PK по KEY_SEQ/importedKeys с группировкой составных FK
по FK_NAME + KEY_SEQ / getIndexInfo unique с исключением PK-индекса), второй проход для `incomingFks`,
`SqlDialect` SPI + `DialectRegistry` (ServiceLoader) + `GenericDialect`/NoOp, `PostgresDialect` + CHECK-ридер (§4.2).
- **AC-5**: дано Testcontainers PG с песочницей, когда `introspect(conn, schema)`, тогда все таблицы/колонки/типы/size/scale/nullable/autoIncrement/default распознаны (assert по каждой).
- **AC-6**: дано составной FK order_items, когда introspect, тогда ОДИН `ForeignKeyMeta` с двумя sourceColumns в правильном порядке; self-ref employees присутствует; `incomingFks` зеркальны `outgoingFks`.
- **AC-7**: дано CHECK `age >= 18` и `status IN (...)`, когда introspect, тогда они атрибутированы нужным колонкам; NOT NULL-чек в список не попал.
- **AC-8**: дано соединение с неподдержанной СУБД (GenericDialect), когда introspect, тогда CHECK-списки пусты и в логе WARN (без падения).

### IT-3 — Граф зависимостей (core.graph)
Шаги: `DependencyGraph.from`, `findCycles()` (DFS white/gray/black), `resolveInsertOrder` (DFS-постобработка,
self-ref → deferred, nullable FK + skip → пропуск, non-nullable цикл → `UnresolvableCycleException`).
- **AC-9**: дано фикстура `order_items → orders → customers`, `order_items → products → categories`, когда resolveInsertOrder(order_items), тогда родители раньше детей, целевая таблица последняя.
- **AC-10**: дано self-ref employees (nullable manager_id), когда resolve, тогда employees один раз в order + один DeferredFk.
- **AC-11**: дано цикл A↔B с nullable ребром, когда resolve, тогда цикл разорван через deferred, исключения нет.
- **AC-12**: дано цикл A↔B обе стороны NOT NULL, когда resolve, тогда `UnresolvableCycleException` с именами таблиц и constraint'ов в сообщении.
- **AC-13**: дано skipNullableForeignKeys=true и nullable FK, когда resolve, тогда родитель не попадает в order.

### IT-4 — Генерация значений (core.generation, core.spi)
Шаги: `ByTypeGenerators` (INTEGER/BIGINT, VARCHAR/TEXT с учётом size, DATE/TIMESTAMP, BOOLEAN,
NUMERIC/DECIMAL с учётом scale), `HeuristicGenerators` (DataFaker: email/first_name/last_name/phone/address,
case-insensitive regex), `GeneratorRegistry` (приоритет override → эвристика → тип),
`UniquenessTracker` (Map<UniqueConstraintMeta, Set<List<Object>>>, лимит 20 попыток → исключение),
`SimpleCheckParser` (`> >= < <=`, BETWEEN, IN → сужение диапазона/выбор из списка), seed в GenerationContext.
- **AC-14**: дано NOT NULL без DEFAULT, когда 1000 генераций, тогда ни одного null.
- **AC-15**: дано UNIQUE(email), когда 500 генераций, тогда 500 различных значений; дано UNIQUE c диапазоном CHECK из 2 значений, когда 3-я генерация, тогда понятное исключение о невозможности уникальности (не зависание).
- **AC-16**: дано CHECK `age >= 18`, `score BETWEEN 0 AND 100`, `status IN ('NEW','DONE')`, когда генерация, тогда все значения удовлетворяют паттернам; нераспознанный CHECK → fallback по типу + WARN.
- **AC-17**: дано override для колонки `email`, когда generate, тогда сработал override, а не эвристика; VARCHAR(10) → длина ≤ 10; NUMERIC(10,2) → scale ≤ 2.
- **AC-18**: дано одинаковый seed, когда две генерации строки, тогда значения идентичны.

### IT-5 — Планировщик (core.plan)
Шаги: `InsertPlanner.buildPlan(target, rowCount, policy)` по эскизу roadmap; `generateRow`
(FK-значения из уже сгенерированных строк родителя, составные FK — целиком из одной строки);
`rowsNeededForParent` (ONE_SHARED: 1 родитель на пачку; ONE_PER_CHILD: по строке на ребёнка);
`resolveDeferred` → многоколоночный `DeferredUpdate` (§5.1); маркер `PendingGeneratedValue` для авто-PK
в direct-режиме, явные PK в script-режиме (§4.4).
- **AC-19**: дано песочница-фикстура, когда buildPlan(order_items, 10, ONE_SHARED), тогда порядок шагов топологический, order_items = 10 строк, каждый родитель ≥ 1 строки.
- **AC-20**: дано ONE_PER_CHILD, когда buildPlan(order_items, 10), тогда у каждого прямого родителя 10 строк, FK каждой child-строки ссылается на существующую строку плана.
- **AC-21**: дано составной FK, когда план построен, тогда пара (order_id, product_id) взята из ОДНОЙ строки-родителя (не перемешана).
- **AC-22**: дано employees self-ref, когда план, тогда INSERT c NULL manager_id + DeferredUpdate после всех шагов.
- **AC-23**: дано preferDefaultsOverGeneration=true и NOT NULL+DEFAULT, когда план, тогда колонка отсутствует в columnValues.

### IT-6 — Export (core.export)
Шаги: `SqlScriptExporter` (multi-row VALUES где supportsMultiRowValues, `quoteIdentifier`/`formatLiteral`
через диалект, блок UPDATE для deferred, обёртка deferred-statements при циклах);
`JdbcDirectExecutor` (autoCommit=false, batch, RETURN_GENERATED_KEYS + подстановка в детей,
rollback с указанием шага/таблицы, восстановление autoCommit и FK-checks в finally).
- **AC-24**: дано план для order_items на Testcontainers PG, когда `SqlScriptExporter` → текст → `Statement.execute`, тогда скрипт исполняется без ошибок, FK/UNIQUE/CHECK валидны (проверка SQL-запросами).
- **AC-25**: дано тот же план, когда `executeDirectly`, тогда строки в БД, число совпадает с ExecutionResult, авто-PK детей ссылаются на реальные ключи родителей.
- **AC-26**: дано намеренно сломанный план (дубль UNIQUE), когда executeDirectly, тогда rollback (в БД нет ни одной строки плана), исключение содержит таблицу и шаг.
- **AC-27**: дано non-nullable цикл + wrapInDeferredTransaction=true на PG c DEFERRABLE FK, когда скрипт/исполнение, тогда успех; на не-DEFERRABLE — понятная ошибка/предупреждение.

### IT-7 — Публичный API + e2e (core.api)
Шаги: `TestDataGenerator`, `GenerationRequestBuilder`, `GenerationPolicy.defaults()`, ArchUnit-тест правил §3.3.
- **AC-28**: дано Testcontainers PG + песочница, когда `TestDataGenerator.from(conn, schema).forTable(order_items).rowCount(50).toSqlScript()`, тогда исполняемый скрипт (главный демо-сценарий защиты).
- **AC-29**: дано listTables/describeTable, когда вызов, тогда полный список таблиц и метаданные колонок/связей (пригодны для UI).
- **AC-30**: дано нарушение правил зависимостей пакетов (§3.3), когда ArchUnit-тест, тогда падение (т.е. текущий код правила соблюдает).

### IT-8 — MySQL-диалект
Шаги: `MySqlDialect` (backtick-quoting, литералы, `SET FOREIGN_KEY_CHECKS`), `MySqlCheckConstraintReader`
(8.0.16+), адаптация DDL песочницы, кросс-базовые интеграционные тесты IT-2/IT-6 на MySQL.
- **AC-31**: дано Testcontainers MySQL 8.x + песочница, когда introspect + generate + executeDirectly, тогда всё валидно; составной FK и self-ref распознаны.
- **AC-32**: дано non-nullable цикл + wrapInDeferredTransaction=true на MySQL, когда экспорт, тогда скрипт содержит `SET FOREIGN_KEY_CHECKS=0/1` и исполняется.

### IT-9 — Oracle-диалект
Шаги: `OracleDialect` (quoting, литералы дат `DATE '...'`/`TIMESTAMP '...'`, построчные INSERT при
supportsMultiRowValues=false, SET CONSTRAINTS DEFERRED), `OracleCheckConstraintReader` (ALL_CONSTRAINTS,
фильтр IS NOT NULL), identity/sequence-обработка §4.4, DDL песочницы, optional-тесты (§8).
- **AC-33**: дано Oracle-контейнер (профиль oracleTests), когда полный конвейер, тогда данные валидны; системные NOT NULL-check'и не попали в checks.
- **AC-34**: дано Oracle без контейнера (обычный CI), когда unit-тесты диалекта (formatLiteral/quoting/парсинг fixture-строк SEARCH_CONDITION), тогда зелёные без БД.
- **AC-35**: дано GENERATED ALWAYS AS IDENTITY, когда toSqlScript с явным PK, тогда понятная ошибка с рекомендацией direct-режима (не молчаливый сбой).

### IT-10 — Flyway-адаптер
Шаги: `TestDataFlywayCallback` (AFTER_MIGRATE), `TestDataGeneratorRegistry`, демо-пример + docs `flyway.callbacks=...`.
- **AC-36**: дано Testcontainers PG + 2 миграции + callback, когда `flyway.migrate()`, тогда реестр содержит готовый TestDataGenerator, `forTable(...).toSqlScript()` работает.

### IT-11 — Liquibase-адаптер
Шаги: `LiquibaseTestDataRunner.migrateAndPrepare(...)`, демо + Javadoc об отличии explicit-call от hook.
- **AC-37**: дано Testcontainers PG + changelog, когда migrateAndPrepare, тогда миграции применены и возвращённый генератор работоспособен.

### IT-12 — CLI
Шаги: picocli-команды §5.3, shadow fat-jar, interactive-режим, README с примерами.
- **AC-38**: дано fat-jar и PG с песочницей, когда `generate --table order_items --rows 20 --out data.sql`, тогда файл создан и исполняем; exit code 0.
- **AC-39**: дано `--execute`, когда генерация, тогда строки в БД; дано bad args — exit 2; дано non-nullable цикл — exit 3 и понятный stderr.
- **AC-40**: дано `--password-env`, когда запуск, тогда пароль не передаётся через argv.

### IT-13 — Стабилизация, нагрузка, документация
Шаги: нагрузочный тест 10 000 строк (batch + uniqueness tracker), финальный прогон всех тестов,
README/Javadoc, материалы для текста курсовой (диаграммы компонентов и sequence — для этапа 12 roadmap).
- **AC-41**: дано 10 000 строк для order_items, когда executeDirectly на PG, тогда успех, время замера зафиксировано в отчёте (порог — ориентир, не фейл CI: propose ≤ 60 c на CI-машине, уточнить по факту).
- **AC-42**: дано полный `./gradlew build` + интеграционные профили PG/MySQL, когда прогон, тогда всё зелёное; ограничения (CHECK-парсинг, NoOp, Oracle ALWAYS identity) перечислены в README.

---

## 8. Стратегия тестирования

- **Unit (без БД)**: фикстуры `SchemaFixtures` в testkit (чистые SchemaModel) — graph, generation,
  planner, model; парсеры CHECK — на строках, снятых с реальных СУБД (fixture-файлы). ArchUnit — правила пакетов core.
- **Интеграционные (Testcontainers, обязательны в CI)**: PostgreSQL — основная; MySQL 8.x — кроссбазовость.
  Сценарии: introspection-asserts по всей песочнице; executeDirectly + проверка constraints SQL-запросами;
  скрипт-экспорт → исполнение через Statement; rollback; e2e через фасад; Flyway/Liquibase-адаптеры.
- **Oracle через Testcontainers — реалистично, но дорого**: образ `gvenzl/oracle-free` (Oracle 23ai Free)
  или `gvenzl/oracle-xe` — многoгигабайтный, старт минуты, требует принятия лицензии, на CI-runner'ах
  нестабилен по памяти. **Решение**: Oracle-тесты — отдельный Gradle-профиль `-PoracleTests`
  (JUnit tag `oracle`), запускаются локально/вручную перед защитой; в обычном CI — только unit-тесты
  OracleDialect на fixtures. Честно зафиксировать в отчёте как ограничение покрытия.
  Диалектный минимум, проверяемый без Oracle: quoting, литералы, построчный INSERT, фильтр IS NOT NULL.
- **Нагрузка (IT-13)**: 10k строк, замер, без жёсткого порога-фейла.
- Интеграционные тесты отделены от unit (JUnit tags + Gradle tasks), чтобы `build` без Docker оставался рабочим.

## 9. Риски, ограничения и откат

| # | Риск/ограничение | Митигация |
|---|---|---|
| R1 | Сложные/multi-column CHECK не парсятся → данные могут нарушить constraint при исполнении | Явный WARN + список пропущенных constraint'ов в ExecutionResult; документированное ограничение курсовой; direct-режим падает с откатом — данные не остаются полувставленными |
| R2 | Non-nullable циклы без DEFERRABLE (PG/Oracle) неразрешимы | `UnresolvableCycleException` по умолчанию; opt-in wrapInDeferredTransaction + предварительная проверка deferrable; в тексте работы — «направления развития» |
| R3 | Авто-PK + direct: getGeneratedKeys капризен (Oracle ojdbc, batch) | prepareStatement с массивом имён PK-колонок; fallback sequence.NEXTVAL; интеграционный тест IT-6/IT-9; при неудаче — понятная ошибка с рекомендацией script-режима |
| R4 | Oracle GENERATED ALWAYS IDENTITY отвергает явный PK в скрипте | Детект при introspection, ошибка AC-35 с рекомендацией direct-режима |
| R5 | Oracle Testcontainers тяжёлый/лицензия | Профиль oracleTests вне основного CI (§8), unit-fixtures; ограничение покрытия — в отчёт |
| R6 | MySQL < 8.0.16 без CHECK; NoOp на неизвестных СУБД | Явный WARN, ограничение в README; версия MySQL в тестах — 8.x |
| R7 | Уникальность не сходится (узкий CHECK-диапазон) | Лимит 20 попыток → понятное исключение (AC-15), без бесконечных циклов |
| R8 | getIndexInfo отдаёт не только constraints, но и обычные уникальные индексы; имена FK null на некоторых драйверах | Фильтр PK-индекса; группировка составных FK по FK_NAME, при null-имени — генерация стабильного синтетического имени; проверять на всех трёх СУБД в IT-2/8/9 |
| R9 | `TestDataGeneratorRegistry` (Flyway) — статическое состояние, утечки между тестами | Очистка в @AfterEach, документировать lifecycle; в web-модуле заменить на DI |
| R10 | Разрастание core («божественный модуль») | ArchUnit-правила §3.3 с IT-7; при росте — сплит по варианту B без смены публичного API |

**Откат**: каждая итерация — отдельная ветка/PR; откат = revert PR итерации, предыдущие итерации
самодостаточны (AC проверяемы независимо). Схема пользовательских БД не меняется → отката данных
не требуется; rollback direct-исполнения встроен (AC-26). Fat-jar CLI не публикуется в main без человека.

## 10. Решения человека (2026-12-30)

План одобрен; все открытые вопросы закрыты следующими решениями:

1. **Переименование проекта**: dbfaker → **kwombo**. Базовый пакет **`io.github.markellowww.kwombo`**.
   Все Gradle-модули: `kwombo-model`, `kwombo-core`, `kwombo-dialect-postgres/mysql/oracle`,
   `kwombo-adapter-flyway/liquibase`, `kwombo-cli`, `kwombo-testkit`, будущий `kwombo-web`.
   CLI-команда и fat-jar: `kwombo` (`kwombo-cli-all.jar`), точка входа
   `io.github.markellowww.kwombo.cli.Main`. SPI-файл
   `META-INF/services/io.github.markellowww.kwombo.core.spi.SqlDialect`.
   Имя корневого каталога репозитория остаётся `dbfaker` (GitHub-репозиторий человек переименует сам).
2. **CLI на picocli** — подтверждено (неинтерактивные команды + interactive-режим).
3. **`seed` и `wrapInDeferredTransaction` в `GenerationPolicy`** — подтверждено (IT-3/IT-4).
4. **Многоколоночный `DeferredUpdate`** вместо одноколоночного эскиза roadmap — подтверждено (IT-5).
5. **Минимальные версии СУБД**: MySQL 8.0.16+ (CHECK), Oracle 21c+/23ai Free (тесты) — подтверждено (IT-8/IT-9).