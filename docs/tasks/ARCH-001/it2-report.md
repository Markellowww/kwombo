# ARCH-001 / IT-2 — отчёт разработчика (introspection + dialect SPI + PostgreSQL CHECK)

Ветка: `feature/ARCH-001-it2-introspection` (от main `b7681d6`).
Дата: 2026-12-30. Java 17, Gradle 8.14.3 (wrapper), Windows / cmd.exe.

## СТАТУС: DONE

## Создано

### kwombo-core / `core.spi` (plan §4.1)
- `SqlDialect` — полный контракт плана: `id`, `supports(DatabaseMetaData)`, `checkConstraintReader`,
  `quoteIdentifier`, `formatLiteral(Object, ColumnMeta)`, `supportsMultiRowValues`,
  `deferredSupport` (enum `NONE | DEFERRABLE_ONLY | SESSION_SWITCH`),
  `begin/endDeferredStatements(Connection)`. Последние четыре — default-методы с безопасными
  значениями (true / NONE / пустые списки); переопределяются диалектами в IT-6+.
- `CheckConstraintReader` — `read(Connection, TableRef): List<CheckConstraint>`.
- `NoOpCheckConstraintReader` — пустой список + WARN через SLF4J (без персональных данных).
- `GenericDialect` — ANSI-литералы (`'` → `''`, DATE/TIMESTAMP/TIME ISO, TRUE/FALSE, NULL),
  quoting `"..."`, `supports` всегда false (только fallback), NoOp CHECK.
- `DialectRegistry` — ServiceLoader-обход, `resolve(Connection)` → первый `supports == true`,
  иначе `GenericDialect` + WARN. Конструктор с явным списком для тестов/embedded.

### kwombo-core / `core.introspection`
- `SchemaIntrospector` — интерфейс `introspect(Connection, String schemaName): SchemaModel`
  (null schemaName → `Connection.getSchema()`).
- `JdbcSchemaIntrospector`:
  - `getTables` (только TABLE), `getColumns` (COLUMN_NAME/DATA_TYPE/TYPE_NAME/COLUMN_SIZE/
    DECIMAL_DIGITS/NULLABLE/COLUMN_DEF/IS_AUTOINCREMENT; неизвестный код типа → OTHER + WARN);
  - PK через `getPrimaryKeys`, порядок по KEY_SEQ;
  - FK через `getImportedKeys`: группировка по FK_NAME + порядок колонок по KEY_SEQ;
    при null FK_NAME — группировка по целевой таблице и стабильное синтетическое имя
    `fk_<source>_<target>_<первая колонка>` (план R8);
  - **инвариант FK из ревью IT-1 (lesson №8)**: `buildForeignKey` в introspector отвергает
    пустые/разнодлинные/null-списки колонок (`IllegalStateException`), модель не тронута;
  - UNIQUE через `getIndexInfo(unique=true)`, PK-индекс исключён (сравнение набора колонок с PK),
    статистические строки (`tableIndexStatistic`) отброшены (план R8);
  - CHECK — через `dialect.checkConstraintReader()`, атрибуция к колонке минимальным парсером;
  - второй проход: `incomingFks` зеркальны `outgoingFks` (те же instance'ы FK).
  - Детерминированный порядок: таблицы/колонки/FK/UNIQUE отсортированы по имени
    (lesson №7 — Map.copyOf не гарантирует порядок; SortList до упаковки в record).
- `CheckColumnAttribution` (package-private) — минимальная атрибуция IT-2: сравнения с литералом,
  BETWEEN, IN, PG-нормализованные формы (`(col)::text = ANY (ARRAY[...])`, BETWEEN как
  `(col >= a) AND (col <= b)` — конъюнкты одной колонки). Multi-column/OR/функции → null,
  introspector логирует WARN со списком constraint-имён. Полный `SimpleCheckParser` — IT-4.

### kwombo-dialect-postgres
- `PostgresDialect` — `supports` по productName "postgresql" (case-insensitive contains),
  quoting `"..."`, литералы ANSI (делегирует GenericDialect), `DEFERRABLE_ONLY`,
  begin/end: `SET CONSTRAINTS ALL DEFERRED` / `IMMEDIATE`.
- `PostgresCheckConstraintReader` — `pg_constraint contype='c'` + `pg_get_constraintdef`,
  join `pg_class` **и `pg_namespace` с фильтром по схеме** (§4.2, баг roadmap исправлен),
  PreparedStatement (без конкатенации SQL). NOT NULL-чеки (`contype='n'`) не попадают.
- `META-INF/services/io.github.markellowww.kwombo.core.spi.SqlDialect` — регистрация.

### Тесты (24 новых)
- Unit core (13): `GenericDialectTest` (4), `DialectRegistryTest` (3, JDK-прокси вместо
  mock-библиотеки — новых зависимостей нет), `CheckColumnAttributionTest` (6).
- Unit dialect-postgres (5): `PostgresDialectTest` — supports/quoting/литералы/deferred/
  ServiceLoader-регистрация.
- Integration (6): `PostgresIntrospectionIT` (`@Tag("integration")`, Testcontainers
  postgres:16-alpine, свежая random-схема на тест, strip-then-split по lesson №4,
  подключение через PGSimpleDataSource по lesson №6).

## ПРОВЕРЕНО (фактические прогоны)

| Команда | Результат |
|---|---|
| `gradlew.bat :kwombo-core:compileJava` (после каждого шага) | BUILD SUCCESSFUL |
| `gradlew.bat :kwombo-dialect-postgres:compileJava` | BUILD SUCCESSFUL |
| `gradlew.bat build --no-daemon` (без Docker) | BUILD SUCCESSFUL; **81 unit-тест, 0 failures** (model 41, core 14, dialect-postgres 6, testkit 15, smoke cli/mysql/oracle/flyway/liquibase 5) |
| `gradlew.bat integrationTest --no-daemon` (Docker Desktop) | BUILD SUCCESSFUL; **16 интеграционных тестов, 0 failures** (PostgresIntrospectionIT 6 + PostgresSandboxIT 10) |

Числа — из XML-отчётов `*/build/test-results/{test,integrationTest}/TEST-*.xml`.

## Критерии приёмки

- **AC-5 PASS** — `ac5AllTablesAndColumnsRecognized`: все 11 таблиц; по каждой колонке assert
  типа/size/scale/nullable/autoIncrement/default (BIGSERIAL→nextval, NUMERIC(10,2), TEXT→VARCHAR
  nativeTypeName "text", DEFAULT 'NEW'/0.00/true/CURRENT_TIMESTAMP/1/0, DATE nullable и т.д.).
- **AC-6 PASS** — `ac6CompositeForeignKeyIsSingleMetaWithOrderedColumns`:
  fk_order_items_order_product — ровно ОДИН ForeignKeyMeta, sourceColumns
  [order_id, product_id], targetColumns [id, product_id]; одинарный FK на products отдельно.
  `ac6SelfReferenceAndMirroredIncomingFks`: self-ref employees есть и зеркален; все 10 FK
  песочницы зеркальны (incoming==outgoing по count и instance), инвариант длин проверен.
- **AC-7 PASS** — `ac7ChecksAttributedToColumnsAndNoNotNullChecks`: chk_customers_age → age,
  chk_orders_status → status (PG-форма `= ANY (ARRAY[...])` распознана), BETWEEN-чеки
  quantity/score и price тоже атрибутированы; ровно 5 CHECK всего, ни одного IS NOT NULL.
- **AC-8 PASS** — unit: `GenericDialectTest.noOpReaderReturnsEmptyListWithoutThrowing`,
  `DialectRegistryTest.unsupportedDatabaseFallsBackToGenericDialect` (WARN через slf4j-simple);
  integration: `ac8GenericDialectProducesEmptyChecksOnRealDatabase` — пустой registry на живом
  PG: все CHECK-списки пусты, остальная introspection работает, без падения.

## Отклонения от плана и заметки

1. **SqlDialect**: `supportsMultiRowValues`/`deferredSupport`/`begin/endDeferredStatements` —
   default-методы (разрешено заданием: минимальное подмножество для IT-2, контракт не сломан).
   PostgresDialect их уже переопределяет — задел для IT-6.
2. **Атрибуция CHECK чуть шире минимума**: поддержаны PG-нормализованные формы `= ANY (ARRAY[...])`
   и AND-конъюнкты одной колонки — иначе AC-7 на реальном PG не проходит (PG переписывает IN/BETWEEN).
   Парсер остаётся минимальным: column-to-column сравнения, OR, функции — не атрибутируются (WARN).
3. **null FK_NAME**: группировка по целевой таблице (драйвер без имён не позволяет различить два
   FK на одну и ту же цель — они сольются; задокументировано в коде; PG/MySQL/Oracle имена дают).
4. **GenericDialect — singleton INSTANCE + приватный конструктор**: ServiceLoader его не грузит
   (fallback по плану), в `META-INF/services` не зарегистрирован.
5. Новых зависимостей нет; kwombo-model, mysql/oracle-модули, testkit main — не тронуты.
6. Посторонние наблюдения (не правил): в корне репозитория лежат артефакты отладки IT-0
   (`ci-*.log`, `tc-*.jar`, `dj-*.jar`, `deps*.txt` и т.п.) — вне .gitignore, кандидаты на уборку
   отдельной задачей; `PostgresSandboxIT.applyDdl` дублирует strip-then-split (открытая задача
   testkit из lessons №4) — новый IT-тест следует тому же образцу.