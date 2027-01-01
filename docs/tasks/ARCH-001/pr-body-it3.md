## ARCH-001 IT-3 — граф зависимостей + GenerationPolicy SPI

Четвёртая итерация по одобренному плану (`docs/tasks/ARCH-001/plan.md`, §3.3 / §4.3 / §5.1 / IT-3).

### Что внутри
- **core.graph**: `DependencyGraph` (`from(SchemaModel)`, `findCycles()` DFS white/gray/black,
  `resolveInsertOrder(target, policy)` — трёхфазный алгоритм: self-ref → разрыв циклов → DFS-постобработка),
  `InsertOrderResult`, `DeferredFk`, `UnresolvableCycleException` (таблицы + constraint'ы в сообщении).
- **core.spi**: `GenerationPolicy` (record по §5.1 + `defaults()`), `ParentRowStrategy`
  (ONE_SHARED / ONE_PER_CHILD), `ValueGenerator`, `GenerationContext` (UniquenessTracker — заглушка до IT-4).
- **testkit**: `SchemaFixtures` — чистые SchemaModel-фикстуры (цепочка, self-ref, циклы nullable/required/mixed,
  параллельные FK, out-of-schema FK) + билдеры.
- Детерминированный обход (сортировки TableRef/FK) — результат стабилен между запусками.
- FK вне схемы: NOT NULL → fail-fast ISE; nullable → ребро удаляется без deferred.

### Ревью-фикс (цикл 1/3)
- **BLOCKER-1**: hang при параллельных FK в цикле — `cycleEdges` теперь фильтрует `removed`,
  прогресс гарантирован (≤ |E| итераций), fail-fast при отсутствии прогресса,
  в сообщение исключения попадают только живые constraint'ы. Тесты с `assertTimeoutPreemptively`.
- MINOR: Javadoc `findCycles` / `InsertOrderResult` / `DeferredFk` приведены в соответствие поведению.

### Проверки
- **190 тестов, 0 failures** (161 unit + 29 integration, регрессия IT-2 зелёная).
- AC-9…AC-13 PASS: топологический порядок, self-ref deferred, nullable-цикл разорван,
  non-nullable цикл → UnresolvableCycleException, skip nullable FK.
- Плюс: 3-табличные циклы, два независимых цикла, ромб, mixed-цикл, wrap-режим,
  параллельные FK (все сценарии ревью), детерминированность, конкурентность.
- Reviewer: **APPROVED** после фикса; отклонения (FK вне схемы, отдельная фаза разрыва,
  target-last только ациклический) — приняты.

Отчёты: `docs/tasks/ARCH-001/it3-report.md`, `it3-test-report.md`.

Следующая итерация: IT-4 — генерация значений (GeneratorRegistry, DataFaker, UniquenessTracker, CHECK-парсер).