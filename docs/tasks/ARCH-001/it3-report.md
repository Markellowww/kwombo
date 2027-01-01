# ARCH-001 / IT-3 — отчёт разработчика (граф зависимостей + generation policy SPI)

Ветка: `feature/ARCH-001-it3-graph` (от main `5e01458`).
Дата: 2026-12-30. Java 17, Gradle 8.14.3 (wrapper), Windows / cmd.exe.

## СТАТУС: DONE

## Создано

### kwombo-core / `core.spi` (plan §3.3, §5.1–5.2)
- `GenerationPolicy` — record ровно по §5.1: `skipNullableForeignKeys`,
  `preferDefaultsOverGeneration`, `wrapInDeferredTransaction`, `parentRowStrategy`,
  `columnOverrides Map<String,ValueGenerator>`, `randomSeed Long` (nullable — без фиксированного seed);
  `defaults()` = false/false/false/ONE_SHARED/пустые overrides/null seed.
  Защитные копии в компактном конструкторе (`Map.copyOf`, `Objects.requireNonNull`) — конвенция IT-1.
- `ParentRowStrategy` — enum `ONE_SHARED` / `ONE_PER_CHILD`.
- `ValueGenerator` — `@FunctionalInterface generate(ColumnMeta, GenerationContext): Object`.
- `GenerationContext` — минимальный контракт IT-3: `currentRowValues()` (значения текущей строки,
  детерминированный порядок — требование lesson №7 к реализациям) + `uniquenessTracker()`;
  вложенный интерфейс `UniquenessTracker` (`isUnique`/`register`) — заглушка допустима,
  реальная реализация в IT-4.
- `package-info.java` обновлён (generation-контракты теперь в spi, а не «придут в IT-4»).
- Дублирования нет: SqlDialect/CheckConstraintReader/DialectRegistry/GenericDialect из IT-2 не тронуты.

### kwombo-core / `core.graph` (plan §3.3, §4.3, §7 IT-3)
- `DependencyGraph` — `from(SchemaModel)`, `findCycles()`, `resolveInsertOrder(TableRef, GenerationPolicy)`.
  - `findCycles()`: DFS white/gray/black по всей схеме; self-ref — цикл из одной таблицы;
    циклы канонизируются (минимальная таблица первая), дедуплицируются, список отсортирован.
  - `resolveInsertOrder`: трёхфазный алгоритм (см. «Решения» ниже):
    (1) self-ref → всегда deferred; nullable FK + skipNullableForeignKeys → ребро удаляется;
    (2) циклы разрываются по одному ребру: первое nullable в детерминированном порядке обхода;
    без nullable — `UnresolvableCycleException`, либо при `wrapInDeferredTransaction=true`
    первое ребро цикла → deferred (проверка DEFERRABLE на уровне СУБД — IT-6, здесь только политика);
    (3) DFS-постобработка по ациклическому остатку — родители раньше детей.
  - Детерминированность (lesson №7): публичные компараторы `TABLE_ORDER` (schema, name) и
    `FK_ORDER` (constraintName, source, target); все обходы через TreeSet/отсортированные списки;
    `Map.copyOf` внутри графа используется только для lookup, не для обхода.
- `InsertOrderResult` — record `(List<TableRef> order, List<DeferredFk> deferred)`, `List.copyOf`.
- `DeferredFk` — record `(TableRef table, ForeignKeyMeta fk)`; table = владелец FK (source).
- `UnresolvableCycleException` — RuntimeException; сообщение содержит таблицы (schema.name)
  и constraint-имена цикла + подсказку (nullable FK / wrapInDeferredTransaction).

### kwombo-testkit
- `SchemaFixtures` — чистые SchemaModel-фикстуры без БД (testkit зависит только от model):
  `linearChain()` (order_items→orders→customers, →products→categories, составной FK как в песочнице),
  `selfReference()` (employees.manager_id nullable), `nullableCycle()`, `requiredCycle()`,
  `mixedCycle()` (a→b nullable, b→a NOT NULL), `nullableFkOutsideSchema()`, `requiredFkOutsideSchema()`;
  билдеры `table()/column()/fk()/assemble()` с зеркалированием incomingFks как в introspector.
  Имена таблиц/constraint'ов совпадают с DDL песочницы.

### Тесты (21 новый, без БД, новых зависимостей нет)
- `DependencyGraphTest` (17): AC-9…AC-13, mixed-cycle регрессия, wrapInDeferredTransaction
  на NOT NULL цикле, skip не трогает NOT NULL родителей, детерминированность (5 повторов +
  пересобранный SchemaModel с другим порядком map), findCycles на всех фикстурах,
  out-of-schema nullable/NOT NULL, неизвестный target, иммутабельность результата.
- `GenerationPolicyTest` (4): defaults по §5.1, защитная копия columnOverrides (обе стороны),
  null-guards, ValueGenerator как лямбда + стаб-контекст.

## ПРОВЕРЕНО (фактические прогоны)

| Команда | Результат |
|---|---|
| `gradlew.bat :kwombo-core:compileJava --no-daemon` (после каждого шага) | BUILD SUCCESSFUL |
| `gradlew.bat :kwombo-testkit:compileJava --no-daemon` | BUILD SUCCESSFUL |
| `gradlew.bat :kwombo-core:test --no-daemon` | BUILD SUCCESSFUL (71 тест core, 0 failures) |
| `gradlew.bat build --no-daemon` (без Docker) | BUILD SUCCESSFUL in 1m 5s; **138 unit-тестов, 0 failures, 0 skipped** |
| `gradlew.bat integrationTest --no-daemon` (Docker Desktop) | BUILD SUCCESSFUL in 1m 44s; **29 интеграционных, 0 failures** (регрессия IT-2: PostgresIntrospectionIT 7 + EdgeCasesIT 12 + PostgresSandboxIT 10) |

Итого **167 тестов, 0 failures** (было 146 после IT-2 → +21). Числа — из XML
`*/build/test-results/{test,integrationTest}/TEST-*.xml`. Ни один существующий тест не отключён и не ослаблен.

## Критерии приёмки

- **AC-9 PASS** — `ac9LinearChainParentsComeBeforeChildrenAndTargetIsLast`: точный порядок
  `[customers, categories, products, orders, order_items]` (родители раньше детей, target последний;
  customers раньше categories — DFS идёт по FK, отсортированным по constraint-имени:
  fk_order_items_order_product ведёт в orders→customers до products).
- **AC-10 PASS** — `ac10SelfReferenceAppearsOnceInOrderWithOneDeferredFk`: employees один раз
  в order + ровно один DeferredFk (fk_employees_manager).
- **AC-11 PASS** — `ac11NullableCycleIsBrokenViaDeferredWithoutException`: цикл разорван через
  deferred (fk_cycle_a_nullable_b), исключения нет, обе таблицы в order.
- **AC-12 PASS** — `ac12NotNullCycleThrowsWithTableAndConstraintNames`: UnresolvableCycleException,
  сообщение содержит cycle_a_required, cycle_b_required, fk_cycle_a_required_b, fk_cycle_b_required_a.
- **AC-13 PASS** — `ac13SkipNullableForeignKeysLeavesParentOutOfOrder`: при skip=true nullable-родитель
  не попадает в order (employees только сам; nullable-цикл схлопывается до target без deferred);
  NOT NULL родители не пропускаются (`skipNullableForeignKeysDoesNotSkipNotNullParents`).
- Плюс: детерминированность двух/пяти прогонов идентична, включая пересборку SchemaModel с другим
  порядком итерации map; findCycles проверен на всех фикстурах; wrapInDeferredTransaction=true
  разрывает NOT NULL цикл через deferred.

## Решения и отклонения (зафиксировать для ревью)

1. **FK на таблицу вне схемы (риск №1 ревью IT-2)** — решено осознанно:
   NOT NULL FK → `IllegalStateException` с constraint-именем и schema.table отсутствующего родителя
   (обязательные данные родителя сгенерировать невозможно — fail fast);
   nullable FK → ребро молча удаляется, родитель не попадает в order и НЕ становится deferred
   (обновлять нечего — строки родителя не будет), независимо от skipNullableForeignKeys.
   Тесты: `nullableFkOutsideSchemaIsSkippedWithoutPullingMissingParent`,
   `notNullFkOutsideSchemaFailsFastWithClearMessage`.
2. **Разрыв циклов — отдельная фаза, не «defer на месте» в DFS.** Наивный однопроходный
   DFS-постобработка с отсрочкой ребра в момент обнаружения цикла некорректен: nullable-ребро
   цикла может быть уже пройдено по стеку, когда цикл замыкается через NOT NULL ребро
   (фикстура mixedCycle: отсрочить надо a→b, но post-order уже поставил бы b раньше a и
   нарушил бы not-null b→a). Реализовано: итеративный поиск цикла (DFS white/gray/black) →
   выбор ребра (первое nullable в порядке обхода; иначе только при wrapInDeferredTransaction) →
   удаление → повтор до ацикличности → постобработка. Регрессионный тест
   `mixedCycleDefersTheNullableEdgeEvenWhenCycleClosesThroughNotNullEdge`.
3. **Целевая таблица последняя — гарантируется для ациклического случая (AC-9).** При разрыве
   цикла через ребро САМОГО target порядок `[target, второй участник]` (обе таблицы в order):
   deferred UPDATE ссылается на строки второго участника, они обязаны быть в order; топологический
   порядок оставшихся рёбер соблюдён. В mixed-cycle наоборот `[mixed_a, mixed_b]` — NOT NULL b→a
   требует a раньше. Javadoc resolveInsertOrder это документирует; «target всегда последний»
   для циклов физически невозможно без нарушения NOT NULL FK.
4. **Таблицы, отрезанные разрывом цикла, досеиваются в order** (нужны для deferred UPDATE);
   корни поиска циклов включают target'ы уже отложенных рёбер (могут замыкать дальнейшие циклы).
5. **GenerationContext — минимальный интерфейс** (значения строки + вложенный UniquenessTracker
   isUnique/register); реализация и seed-aware random — IT-4, как разрешено заданием.
   Вложенный (а не отдельный файл) — чтобы не плодить публичные типы сверх списка плана §3.3.
6. **findCycles возвращает канонические пути таблиц** (List<List<TableRef>>, self-ref = путь из
   одной таблицы); план не фиксировал тип возвращаемого значения — выбран детерминированный, дедуплицированный.
7. Новых зависимостей нет; kwombo-model, generation/planner/export, диалекты, адаптеры, CLI — не тронуты.
8. Промежуточные падения в процессе разработки (исправлены до финального прогона):
   BOM/перекодировка тестового файла после правки через PowerShell (файл перезаписан без BOM);
   две итерации алгоритма (white-set поиска цикла; досев отрезанных участников) — обе покрыты тестами.
9. Посторонние наблюдения (не правил): артефакты отладки IT-0 в корне репозитория по-прежнему
   вне .gitignore (перечислены в it2-report.md); дублирование strip-then-split в IT-тестах — открытая
   задача testkit (lessons №4).

## Исправления после ревью (цикл 1/3)

Дата: 2027-01-01. Ветка та же, вход HEAD `e226a27`; исправления — коммит
`fix(ARCH-001): IT-3 review fixes ...` поверх него (хэш — в git log ветки).

### BLOCKER-1 — hang при параллельных FK между парой таблиц цикла (исправлено)

`kwombo-core/.../core/graph/DependencyGraph.java`:
1. `cycleEdges(cycle, removed)` — теперь принимает `removed` и фильтрует уже удалённые рёбра:
   на каждом хопе цикла кандидат — `min(FK_ORDER)` среди ЖИВЫХ параллельных рёбер.
   `chooseBreakingEdge(cycle, policy, removed)` пробрасывает `removed`. Каждая итерация фазы 2
   гарантированно удаляет новое ребро → завершение ≤ |E| итераций, hang невозможен.
2. Защитная проверка прогресса в фазе 2: `if (!removed.add(toDefer)) throw IllegalStateException`
   (fail-fast вместо бесконечного цикла, если инвариант когда-нибудь нарушится).
3. Побочный эффект фикса 1: в сообщение `UnresolvableCycleException` попадают только живые рёбра —
   уже отложенные FK больше не перечисляются (проверяется ассертом в тесте).

### MINOR-1/2/3 — Javadoc (исправлено)
- `DependencyGraph.findCycles()`: «All dependency cycles» → «cycles found by DFS back-edges;
  not necessarily all elementary cycles» (риск №3 tester'а).
- `InsertOrderResult`: «target table is last» → «last in the acyclic case; see resolveInsertOrder».
- `DeferredFk`: убрано «skipped nullable FKs left to the planner» (skipped-рёбра удаляются без DeferredFk).

### Тесты (`DependencyGraphEdgeCasesTest`, 17 → 20; все новые под assertTimeoutPreemptively(10s))
- `twoNullableParallelFksInCycleAreBrokenViaDeferredWithoutHang` — два nullable параллельных FK
  (min по FK_ORDER — nullable) + NOT NULL обратное ребро: оба прямых ребра отложены, цикл разорван,
  без hang. На старом коде сценарий зацикливался.
- `wrapWithParallelFksDefersRemainingRequiredEdgeWithoutHang` — nullable-min + NOT NULL-parallel,
  wrap=true: сначала nullable, затем живое NOT NULL ребро через wrap → успех без hang
  (закрывает риск №2 tester'а).
- `wrapWithAllNotNullParallelFksDefersEveryForwardEdgeWithoutHang` — все рёбра NOT NULL + wrap:
  оба параллельных прямых ребра отложены, обратное остаётся живым (порядок валиден).
- Существующий `parallelNullableFkDoesNotDissolveRequiredCycle` усилен (не ослаблен): обёрнут
  в `assertTimeoutPreemptively(10s)` (на старом коде этот сценарий — hang, а не исключение);
  добавлены ассерты: сообщение содержит живые constraint'ы и НЕ содержит уже отложенный FK.
  Имена constraint'ов приведены к общему билдеру `parallelPairCycle(...)`
  (`fk_par_a_b_opt` < `fk_par_a_b_req` по FK_ORDER — nullable именно min).

### ПРОВЕРЕНО (фактические прогоны, числа из XML `*/build/test-results/{test,integrationTest}/TEST-*.xml`)

| Команда | Результат |
|---|---|
| `gradlew.bat :kwombo-core:compileJava --no-daemon` (после правок) | BUILD SUCCESSFUL |
| `gradlew.bat :kwombo-core:test --no-daemon --tests "...core.graph.*"` | BUILD SUCCESSFUL (37 графовых тестов) |
| `gradlew.bat build --no-daemon --rerun-tasks` | BUILD SUCCESSFUL in 30s; **158 unit, 0 failures, 0 errors, 0 skipped** (было 155) |
| `gradlew.bat integrationTest --no-daemon --rerun-tasks` (первый) | FAILED — Docker Desktop не был запущен (окружение, не код); запущен Docker Desktop 29.8.2 |
| `gradlew.bat integrationTest --no-daemon` (после старта Docker) | BUILD SUCCESSFUL; **29 IT, 0 failures, 0 errors, 0 skipped** (регрессия IT-2: 7 + 12 + 10) |

Итого **187 тестов, 0 failures** (было 184 → +3). Ни один тест не отключён и не ослаблен.