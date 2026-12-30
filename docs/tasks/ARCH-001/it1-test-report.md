# ARCH-001 / IT-1 — Отчёт тестировщика (доменная модель kwombo-model)

Дата: 2026-12-30. Ветка: `feature/ARCH-001-it1-model`, базовый коммит `1a8125f`.
Этап: tester после developer (`it1-report.md`).

СТАТУС: DONE

## Матрица покрытия AC (IT-1)

| AC | Формулировка | Тесты | Результат |
|---|---|---|---|
| AC-3 | `columnByName("missing")` → исключение; существующее имя → та самая колонка | `DomainModelTest$ColumnByName.throwsWhenColumnIsMissing`, `returnsTheSameColumnWhenNameExists`; дополнено `DomainModelEdgeCasesTest$ColumnByNameBoundaries`: пустой список колонок, case-sensitivity, null-имя → NPE, дубликаты имён → первая колонка | PASS |
| AC-4 | Составной FK: одна NOT NULL → `isNullable=false`; все nullable → `true` | `DomainModelTest$ForeignKeyNullability.compositeFkIsNotNullableWhenOneColumnIsNotNull` (NOT NULL в обеих позициях), `compositeFkIsNullableWhenAllColumnsAreNullable`; дополнено `DomainModelEdgeCasesTest$SingleColumnFkNullability`: одиночный FK (nullable / NOT NULL), решение по sourceColumns (не по targetColumns), отсутствующая source-колонка → IAE, null TableMeta → NPE | PASS |

Уровни: только JUnit 5 (чистая логика records). Mockito/@WebMvcTest/@DataJpaTest не нужны —
в модели нет моков, контроллеров и БД; Testcontainers не запускался (Docker для unit не требуется,
план §8: `build` без Docker).

## Сверка с источником Домен.md

Все 7 records совпадают с источником по именам, порядку и типам полей:

| Record | Поля (порядок сохранён) | Методы |
|---|---|---|
| `TableRef` | `String schema, String name` | — |
| `CheckConstraint` | `String name, String rawExpression` | — |
| `ColumnMeta` | `name, JDBCType sqlType, nativeTypeName, int size, int scale, boolean nullable, boolean autoIncrement, defaultValueExpr, List<CheckConstraint> checks` (9 полей) | — |
| `ForeignKeyMeta` | `constraintName, TableRef sourceTable, List<String> sourceColumns, TableRef targetTable, List<String> targetColumns` | `boolean isNullable(TableMeta)` ✓ |
| `UniqueConstraintMeta` | `String name, List<String> columns` | — |
| `TableMeta` | `TableRef ref, columns, primaryKeyColumns, outgoingFks, incomingFks, uniqueConstraints` | `ColumnMeta columnByName(String)` ✓ |
| `SchemaModel` | `Map<TableRef, TableMeta> tables` | `TableMeta get(TableRef)` — `tables.get(ref)`, null при отсутствии, как в источнике ✓ |

Оценка отклонений developer'а — все разумны:
1. `IllegalArgumentException` в `columnByName`: тип исключения в Домен.md не задан; IAE —
   стандартный выбор для «аргумент не найден», сообщение содержит имя колонки и таблицы. Принято.
2. null для `nativeTypeName`/`defaultValueExpr`: соответствует семантике JDBC metadata
   (тип не сообщён / DEFAULT отсутствует), задокументировано в javadoc и закреплено тестом
   `columnMetaAllowsNullNativeTypeAndDefault`. Принято.
3. `List.copyOf`/`Map.copyOf` в компактных конструкторах — требование плана §3.3, проверено
   тестами на обеих сторонах (мутация источника и мутация возвращённой коллекции).
4. `Objects.requireNonNull` на обязательных полях — сверх источника, но контракт не сужает
   валидные входы. Принято.

## Что добавлено (пробелы покрытия)

Новый файл: `kwombo-model/src/test/java/io/github/markellowww/kwombo/model/DomainModelEdgeCasesTest.java`
— 27 тестов в 6 @Nested-группах, без БД, без Thread.sleep, без зависимости от порядка:

- **ColumnByNameBoundaries (4)**: пустой список колонок → IAE с именем; case-sensitivity
  (`ORDER_ID` ≠ `order_id`); `columnByName(null)` → NPE; дубликаты имён → возвращается первая
  колонка (поведение задокументировано тестом; реальная БД дубликаты не выдаёт).
- **SingleColumnFkNullability (6)**: одиночный FK nullable → true, NOT NULL → false (граница AC-4);
  nullable определяется только sourceColumns (одноимённая с target NOT NULL колонка не влияет);
  отсутствующая source-колонка → IAE из columnByName; `isNullable(null)` → NPE;
  пустой sourceColumns → vacuous true (вырожденный вход, задокументировано, см. риски).
- **NullGuards (9)**: NPE на null во всех обязательных полях всех 7 records (включая все 6
  компонентов TableMeta и все 5 ForeignKeyMeta); null-элемент списка → NPE (List.copyOf);
  разрешённость null для nativeTypeName/defaultValueExpr.
- **DefensiveCopiesOfRemainingCollections (4)**: List.copyOf действительно копирует —
  sourceColumns/targetColumns FK, columns UniqueConstraintMeta, primaryKeyColumns/outgoingFks/
  incomingFks/uniqueConstraints TableMeta (мутация исходных ArrayList после конструирования
  не влияет); все эти списки отвергают модификацию (UnsupportedOperationException).
  Ранее были покрыты только columns/checks/tables.
- **ValueSemanticsAsKeys (3)**: equals/hashCode TableRef + схлопывание в HashMap, разные
  schema/name не равны; UniqueConstraintMeta в HashSet (ключ будущего UniquenessTracker),
  порядок колонок значим; `SchemaModel.get(null)` → NPE (следствие Map.copyOf, задокументировано).
- **ConcurrentReads (1)**: 1000 параллельных чтений (parallel stream) columnByName/get/isNullable
  по общим immutable-объектам — без гонок и без sleeps.

Основной код НЕ менялся.

## Проверки (фактические команды и результаты)

| Команда | Результат |
|---|---|
| `gradlew.bat :kwombo-model:build --no-daemon --rerun-tasks` (до правок) | BUILD SUCCESSFUL in 9s; 14 тестов, 0 failures/errors/skipped |
| `gradlew.bat build --no-daemon` (до правок) | BUILD SUCCESSFUL in 8s; все 10 модулей; всего 36 тестов, 0 failures/errors/skipped |
| `gradlew.bat :kwombo-model:build --no-daemon --rerun-tasks` (после добавления тестов) | BUILD SUCCESSFUL in 9s |
| `gradlew.bat build --no-daemon` (после добавления тестов) | BUILD SUCCESSFUL in 8s; все 10 модулей |

Итог по XML `*/build/test-results/test/TEST-*.xml` (подсчёт PowerShell по атрибутам testsuite):
- **kwombo-model: 41 тест** (DomainModelTest 13 + DomainModelEdgeCasesTest 27 + smoke 1),
  0 failures, 0 errors, 0 skipped.
- **Весь проект: 63 теста**, 0 failures, 0 errors, 0 skipped
  (model 41, testkit SandboxScriptsTest 15, 7 smoke-тестов остальных модулей по 1).

Интеграционные тесты (`integrationTest`, Testcontainers) не запускались — вне объёма IT-1
(модель без БД); Docker не требовался.

## Дефекты реализации

Не найдены. NEEDS_FIX не требуется.

## Риски и вопросы (не блокеры)

1. **Вырожденные входы не валидируются** (осознанно, чтобы не расширять контракт Домен.md):
   пустые `sourceColumns`/`targetColumns` FK → `isNullable` возвращает vacuous true;
   mismatch длин source/target не проверяется; дубликаты имён колонок в TableMeta допустимы
   (`columnByName` берёт первую). Introspector (IT-2) такие объекты порождать не должен;
   при желании инварианты можно ужесточить в IT-2+ решением архитектора. Поведение закреплено
   тестами как документация.
2. `SchemaModel.get(null)` → NPE (Map.copyOf не принимает null-ключи даже на чтение),
   тогда как `get(unknownRef)` → null. Контракт «null при отсутствии» из Домен.md относится
   к валидным ref; задокументировано тестом.
3. Постороннее (вне IT-1, не правил): в корне репозитория накопились артефакты прошлых сессий
   (`ci-*.log`, `build-local*.txt`, `dj-*.jar/txt/xml`, `deps*.txt`) — стоит решить с
   documenter/reviewer, чистить ли их или добавить в .gitignore.

## Коммит

Тесты и этот отчёт закоммичены в `feature/ARCH-001-it1-model` (без push/merge).