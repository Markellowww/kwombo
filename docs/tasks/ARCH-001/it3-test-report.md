# ARCH-001 / IT-3 — отчёт тестировщика (граф зависимостей + generation policy SPI)

Ветка: `feature/ARCH-001-it3-graph`, HEAD на момент входа `d46fd14`. Windows / cmd.exe.
Дата: 2026-12-30. Проверял по коду и тестам, не по it3-report.md.

## СТАТУС: DONE

## СДЕЛАНО

- Прочитаны plan.md (§4.3, §5.1, §7 IT-3), it3-report.md, весь новый код
  (`core.graph`: DependencyGraph / InsertOrderResult / DeferredFk / UnresolvableCycleException;
  `core.spi`: GenerationPolicy / ParentRowStrategy / ValueGenerator / GenerationContext;
  testkit SchemaFixtures) и оба тестовых класса developer'а.
- Добавлен **1 новый тестовый класс, 17 тестов**:
  `kwombo-core/src/test/java/io/github/markellowww/kwombo/core/graph/DependencyGraphEdgeCasesTest.java`.
  Существующие тесты и основной код не изменялись, ничего не отключено и не ослаблено.
- Коммит тестов в ту же ветку (без push/merge, ветка не переключалась).

## ПРОВЕРЕНО (фактические прогоны, числа из XML `*/build/test-results/{test,integrationTest}/TEST-*.xml`)

| Команда | Результат |
|---|---|
| `gradlew.bat build --no-daemon --rerun-tasks` (до правок) | BUILD SUCCESSFUL in 2m 14s; **138 unit, 0 failures, 0 errors, 0 skipped** |
| `gradlew.bat integrationTest --no-daemon` | первый запуск — все задачи UP-TO-DATE (кэш developer'а), поэтому перезапущен с `--rerun-tasks` |
| `gradlew.bat integrationTest --no-daemon --rerun-tasks` (до правок) | BUILD SUCCESSFUL in 2m 33s; **29 IT, 0 failures, 0 errors, 0 skipped** (Docker 29.8.2 доступен) |
| `gradlew.bat build --no-daemon --rerun-tasks` (после добавления тестов) | BUILD SUCCESSFUL in 2m 33s; **155 unit, 0 failures, 0 errors, 0 skipped** |
| `gradlew.bat integrationTest --no-daemon --rerun-tasks` (после) | BUILD SUCCESSFUL in 2m 43s; **29 IT, 0 failures, 0 errors, 0 skipped** |

**До: 138 + 29 = 167. После: 155 + 29 = 184. Failures: 0.** Новый класс: 17/17 зелёных.
Заявленные developer'ом числа подтверждены фактическим прогоном.
Стек: чистый JUnit 5 на фикстурах SchemaModel (как в проекте); Mockito/@WebMvcTest/@DataJpaTest
не применялись — в IT-3 нет ни Spring, ни БД-слоя, мокировать нечего; Testcontainers-регрессия IT-2 прогнана.

## Матрица AC (проверка по существу — читал тесты, а не отчёт)

| AC | Тест developer'а | Вердикт | Что проверено |
|---|---|---|---|
| AC-9 | `DependencyGraphTest.ac9LinearChainParentsComeBeforeChildrenAndTargetIsLast` | **PASS** | точный порядок `[customers, categories, products, orders, order_items]`: родители раньше детей, target последний, deferred пуст. Плюс мой ромб-тест подтверждает «target последний» для ациклического случая независимо от формы графа |
| AC-10 | `ac10SelfReferenceAppearsOnceInOrderWithOneDeferredFk` | **PASS** | employees ровно один раз в order; ровно один DeferredFk с верными table/fk/target |
| AC-11 | `ac11NullableCycleIsBrokenViaDeferredWithoutException` | **PASS** | исключения нет, обе таблицы в order, отложен именно nullable-рёберный FK; mixed-cycle регрессия (отсрочка nullable-ребра при замыкании через NOT NULL) тоже зелёная |
| AC-12 | `ac12NotNullCycleThrowsWithTableAndConstraintNames` | **PASS** | именно `UnresolvableCycleException` (не голый ISE); сообщение содержит обе таблицы и оба constraint'а. Мой тест расширил на 3-табличный цикл: все 3 таблицы и 3 constraint'а в сообщении |
| AC-13 | `ac13SkipNullableForeignKeysLeavesParentOutOfOrder` + `skipNullableForeignKeysDoesNotSkipNotNullParents` | **PASS** | nullable-родитель не в order; nullable-цикл схлопывается без deferred; NOT NULL родители не пропускаются |

## Добавленные тесты (17, все зелёные)

1. `threeTableCycleDefersItsOnlyNullableEdge` — длинный цикл A→B→C→A: единственное nullable-ребро отложено, все 3 таблицы в order без потерь/дублей (проверка решения №2/№4 developer'а).
2. `threeTableRequiredCycleThrowsNamingAllTablesAndConstraints` — NOT NULL цикл из 3 таблиц: все имена в сообщении.
3. `findCyclesReturnsCanonicalThreeTableCycle` — канонический путь `[t_a, t_b, t_c]`.
4. `twoIndependentCyclesAreBothBrokenWithAllTablesExactlyOnce` — target с двумя независимыми циклами: по одному deferred на цикл, все 5 таблиц ровно один раз.
5. `unrelatedRequiredCycleDoesNotAffectUnrelatedTarget` — NOT NULL цикл в другой компоненте схемы не мешает resolve employees и не тянется в order; findCycles видит оба цикла.
6. `notNullSelfReferenceIsDeferredInsteadOfRejected` — self-ref NOT NULL → deferred, не исключение (roadmap: self-ref всегда deferred; фаза 1 выполняется раньше поиска циклов — подтверждено).
7. `diamondSharedAncestorIsInsertedExactlyOnceBeforeBothParents` — ромб: общий предок один раз и первым, target последний.
8. `reversedFkListsProduceIdenticalResults` — детерминированность при перевёрнутом порядке FK внутри таблиц (linearChain + mixedCycle) — сверх существующего теста на перемешанный порядок map.
9. `compositeFkWithAnyNotNullColumnMakesCycleUnresolvable` — составной FK (одна колонка nullable, вторая NOT NULL) в цикле: FK не nullable → UnresolvableCycleException.
10. `compositeFkCycleResolvesWithWrapInDeferredTransaction` — тот же цикл с wrap=true разрывается, инварианты соблюдены.
11. `duplicateSelfReferenceFkYieldsSingleDeferredEntry` — дубликат FK в outgoingFks → один DeferredFk, не два.
12. `skipFlagDoesNotMaskRequiredOutOfSchemaFk` — skip=true не маскирует NOT NULL FK вне схемы (ISE с constraint-именем) — решение №1 developer'а.
13. `mixedCycleWithExtraRequiredParentKeepsAllTablesExactlyOnce` — mixed-цикл + NOT NULL родитель на дальней стороне: 3 таблицы без потерь/дублей, base раньше mixed_b, топологическая валидность.
14. `parallelNullableFkDoesNotDissolveRequiredCycle` — параллельные FK (nullable + NOT NULL между той же парой): отсрочка nullable-ребра НЕ растворяет цикл, NOT NULL ребро держит его → исключение.
15. `nullArgumentsAreRejected` — null schema/target/policy → NPE.
16. `emptySchemaRejectsAnyTarget` — пустая схема: findCycles пуст, resolve → IllegalArgumentException.
17. `concurrentResolutionOnSharedGraphIsConsistent` — 8 параллельных resolve на одном графе (invokeAll, без Thread.sleep) — результат идентичен последовательному.

Тесты 1/4/10/13 используют общий ассерт `assertTopologicalAndComplete`: без дублей в order;
каждое неотложенное FK ведёт к родителю строго раньше в order; у каждого deferred FK и
владелец, и target присутствуют в order (нужны строки для UPDATE). Это проверка поведения,
не порядка обхода DFS.

## Проверка алгоритма на mixed-цикле (задание п.4)

Читал `resolveInsertOrder` целиком. Трёхфазность корректна:
- фаза 1 (self-ref/skip/out-of-schema nullable) выполняется до поиска циклов — self-ref NOT NULL не попадает в UnresolvableCycleException;
- фаза 2 ищет цикл заново после каждого удаления ребра, roots включают target'ы отложенных рёбер — вложенные/цепные циклы не теряются (тесты 1, 4);
- фаза 3 досеивает отрезанных участников цикла; `visited` — общий на все корни, дублей нет (тесты 4, 13).
Потери таблиц или двойного включения ни чтением, ни тестами не обнаружено.

## РИСКИ И ВОПРОСЫ (не блокируют IT-3, для reviewer)

1. **Выбор ребра разрыва при нескольких FK между той же парой таблиц.** `cycleEdges()` берёт
   `min(FK_ORDER)` среди рёбер цикла, а `chooseBreakingEdge` проверяет nullability только этого
   представителя. Если между той же парой есть параллельный nullable FK с бо́льшим именем,
   он не будет рассмотрен как кандидат на отсрочку, и цикл с потенциально разрешимым nullable
   ребром может дать UnresolvableCycleException. Поведение консервативное (данные не портятся),
   но не оптимальное; редкая схема. Тест 14 фиксирует текущее корректное-консервативное поведение.
   Кандидат на улучшение в IT-5/IT-6, не дефект IT-3.
2. **Wrap-режим для циклов с параллельными рёбрами**: `removed` содержит только отложенный FK;
   параллельное NOT NULL ребро той же пары остаётся в графе — при wrap=true цикл может
   разорваться не полностью и дать исключение вместо deferred-плана. Экзотика; проверка
   DEFERRABLE всё равно на уровне СУБД (IT-6). Отметить для IT-6.
3. **findCycles не находит все циклы графа** (DFS white/gray/black даёт циклы по обратным
   рёбрам относительно леса обхода, не полный набор элементарных циклов). План AC этого не
   требует («найти циклы» для resolve достаточно — resolve итерирует до ацикличности), но
   название метода может ввести потребителя в заблуждение — вопрос к Javadoc/ревью.
4. Постороннее (не правил): отладочные артефакты IT-0 в корне репозитория вне .gitignore
   (уже отмечено в it2-report.md).
5. Интеграционных тестов именно для графа нет и не требуется: IT-3 — чистая логика на
   SchemaModel; Testcontainers-регрессия IT-2 (29) зелёная.