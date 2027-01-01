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

---

# Повторный прогон после ревью-фиксов (цикл 1/3)

Дата: 2027-01-02. Вход: HEAD `c660e3f` (фиксы developer'а поверх `e226a27`). Ветка та же,
не переключалась, без push/merge. Основной код не менялся — только тесты и этот отчёт.

## СТАТУС: DONE

## ПРОВЕРЕНО (фактические прогоны, числа из XML `*/build/test-results/{test,integrationTest}/TEST-*.xml`)

Docker Desktop доступен (`docker info` → ServerVersion 29.8.2), IT прогнаны живьём.

| Команда | Результат |
|---|---|
| `gradlew.bat build integrationTest --no-daemon --rerun-tasks` (на c660e3f, до моих правок) | BUILD SUCCESSFUL in 50s; **158 unit + 29 IT = 187, 0 failures, 0 errors, 0 skipped** — заявленные developer'ом числа подтверждены |
| `gradlew.bat build integrationTest --no-daemon --rerun-tasks` (после +3 тестов, HEAD `98bd294`) | BUILD SUCCESSFUL in 49s; **161 unit + 29 IT = 190, 0 failures, 0 errors, 0 skipped** |

`DependencyGraphEdgeCasesTest`: 20 → 23, все зелёные. Ничего не отключено и не ослаблено.

## Вердикт по BLOCKER-1 (читал DependencyGraph.java на c660e3f, не отчёт)

**Исправлен корректно.**
1. `cycleEdges(cycle, removed)` выбирает на каждом хопе `min(FK_ORDER)` только среди
   НЕудалённых параллельных рёбер. Цикл ищется `findCycleAmong(root, removed)` с тем же
   фильтром, поэтому хоп без живого ребра невозможен; если инвариант всё же нарушится —
   `orElseThrow(IllegalStateException)`, а не тихое зацикливание. Каждая итерация фазы 2
   удаляет новое ребро → завершение ≤ |E| итераций. **Прогресс гарантирован, hang исключён.**
2. Fail-fast `if (!removed.add(toDefer)) throw IllegalStateException(...)` — корректная
   защита инварианта (при живом кандидате срабатывать не может; это страховка, не логика).
3. Сообщение `UnresolvableCycleException` строится из `cycleEdges(cycle, removed)` —
   только живые рёбра; отложенный FK в список constraint'ов не попадает (проверено
   assertFalse-ассертом в `parallelNullableFkDoesNotDissolveRequiredCycle` и моим новым тестом).
4. MINOR-1/2/3 (Javadoc findCycles / InsertOrderResult / DeferredFk) — проверены по diff
   c660e3f, формулировки соответствуют фактическому поведению.

## Вердикт по спорным ожиданиям тестов («исправлены ожидания, не код»)

**Ожидания соответствуют плану/ревью, не подогнаны.** Разбор по diff c660e3f:
- Изменён только ОДИН существующий тест — `parallelNullableFkDoesNotDissolveRequiredCycle`.
  Его ожидание (`UnresolvableCycleException` без wrap) было ещё в исходном tester-коммите
  e226a27 и НЕ менялось. Изменились имена constraint'ов (`fk_par_a_b_1/2` →
  `fk_par_a_b_req/opt`) и добавлены усиления: `assertTimeoutPreemptively(10s)` + ассерты на
  сообщение (живые FK есть, отложенного нет). Это УСИЛЕНИЕ: в старой версии min по FK_ORDER
  был NOT NULL-рёбером, исключение вылетало до всякой отсрочки и сценарий BLOCKER-1 (повторный
  выбор удалённого ребра) вообще не воспроизводился — на старом коде старый тест был зелёным.
  Новая версия делает nullable-рёбро min-кандидатом и реально гоняет проблемный путь.
- **Семантика nullable-min + NOT NULL-parallel без wrap → UnresolvableCycleException верна.**
  Отсрочка nullable-ребра a→b НЕ разрывает цикл: параллельное NOT NULL ребро того же хопа
  продолжает требовать b раньше a, а NOT NULL b→a требует a раньше b. Без wrap цикл
  неразрешим ПРИ ЛЮБОМ выборе ребра разрыва (в т.ч. если бы алгоритм предпочёл nullable-сиблинг
  с бо́льшим именем — мой новый тест `notNullMinParallelWithNullableSiblingStillThrowsWithoutWrap`
  фиксирует именно этот случай). План §4.3: non-nullable цикл без wrap → исключение. Ожидание
  исключения — единственно корректное; «успех» здесь был бы дефектом (данные не вставить).
- Три новых теста developer'а покрывают все три сценария ревьюера: два nullable параллельных
  (`twoNullableParallelFks...` — успех, оба ребра deferred); nullable-min + NOT NULL-parallel
  без wrap (`parallelNullableFk...` — исключение); wrap + параллельные
  (`wrapWithParallelFks...`, `wrapWithAllNotNullParallelFks...` — успех). Все под
  assertTimeoutPreemptively, ожидания проверены чтением алгоритма — совпадают.
- Ограничение остаётся (не дефект): представитель хопа — min(FK_ORDER) среди живых; если
  разрешимый nullable-сиблинг не min, консервативное исключение вместо потенциального успеха.
  Поведение безопасное; улучшение — IT-5/IT-6 (было риском №1 первого прогона, статус не изменился).

## Регрессия AC-9…AC-13

Все тесты developer'а прогнаны заново (--rerun-tasks), зелёные:
- **AC-9 PASS** — `ac9LinearChainParentsComeBeforeChildrenAndTargetIsLast` (точный порядок, target последний).
- **AC-10 PASS** — `ac10SelfReferenceAppearsOnceInOrderWithOneDeferredFk`.
- **AC-11 PASS** — `ac11NullableCycleIsBrokenViaDeferredWithoutException` + mixed-cycle регрессия.
- **AC-12 PASS** — `ac12NotNullCycleThrowsWithTableAndConstraintNames` (таблицы + constraint'ы в сообщении).
- **AC-13 PASS** — `ac13SkipNullableForeignKeysLeavesParentOutOfOrder` + NOT NULL-родители не пропускаются.
Плюс весь edge-case-набор первого прогона (17) и 3 ревью-регрессии developer'а — зелёные.

## СДЕЛАНО (пробелы закрыты, коммит `98bd294` в ту же ветку)

`kwombo-core/src/test/java/io/github/markellowww/kwombo/core/graph/DependencyGraphEdgeCasesTest.java`, +3 теста:
1. `notNullMinParallelWithNullableSiblingStillThrowsWithoutWrap` — обратный порядок имён:
   NOT NULL — min(FK_ORDER), nullable-сиблинг не рассматривается; без wrap всё равно исключение
   (семантически единственно верное), сообщение содержит живые constraint'ы. Под таймаутом 10s.
2. `threeTableCycleWithParallelRequiredHopResolvesUnderWrap` — 3-табличный NOT NULL цикл,
   один хоп с двумя параллельными рёбрами: под wrap фаза 2 откладывает ОБА ребра хопа в
   последовательных итерациях (прогресс на >2 итерациях), все 3 таблицы в order, инварианты.
3. `concurrentResolutionOfParallelFkCycleIsConsistent` — 8 параллельных resolve на общем
   графе именно с ЦИКЛОМ и параллельными FK (путь BLOCKER-1; прежний concurrency-тест покрывал
   только ациклическую цепочку). invokeAll с таймаутом 20s, без Thread.sleep; результат
   идентичен последовательному.

## РИСКИ И ВОПРОСЫ

1. Консервативный выбор min(FK_ORDER)-представителя хопа (см. выше) — не дефект IT-3,
   кандидат на улучшение в IT-5/IT-6; теперь зафиксирован двумя тестами с обеих сторон.
2. Проверка DEFERRABLE для wrap-режима — по плану на уровне экспорта (IT-6), здесь только
   политика; при переносе в IT-6 не забыть параллельные рёбра (все отложенные FK хопа должны
   быть DEFERRABLE, иначе БД отвергнет план).
3. Постороннее (не правил): отладочные артефакты IT-0 в корне вне .gitignore — по-прежнему открыто.
4. Отдельного файла ревью в docs/tasks/ARCH-001 нет — вердикт ревьюера взят из формулировки
   задания и раздела «Исправления после ревью» it3-report.md; расхождений с кодом не найдено.