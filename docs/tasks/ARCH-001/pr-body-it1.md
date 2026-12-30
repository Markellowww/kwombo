## ARCH-001 IT-1 — доменная модель kwombo-model

Вторая итерация по одобренному плану (`docs/tasks/ARCH-001/plan.md`, §3.3 / IT-1).

### Что внутри
- 7 records в `io.github.markellowww.kwombo.model` точно по доменной модели-источнику:
  `TableRef`, `CheckConstraint`, `ColumnMeta`, `ForeignKeyMeta` (+`isNullable`),
  `UniqueConstraintMeta`, `TableMeta` (+`columnByName`), `SchemaModel` (+`get`).
- Immutable: `List.copyOf` / `Map.copyOf` в компактных конструкторах всех коллекций,
  `requireNonNull` на обязательных полях; `nativeTypeName` / `defaultValueExpr` nullable.
- Модуль остаётся JDK-only — никаких внешних зависимостей.

### Проверки
- **63 теста, 0 failures** по всему проекту (41 в kwombo-model: 13 основных + 27 edge-case + 1 smoke).
- AC-3 PASS: `columnByName` — missing → IAE с именем колонки/таблицы, существующее имя → тот же объект.
- AC-4 PASS: составной FK — одна NOT NULL колонка (в любой позиции) → `isNullable=false`; все nullable → true.
- Reviewer: **APPROVED**. Minor (инвариант непустых FK-колонок) перенесён в IT-2; детерминированный обход `Map` — заметка для IT-3/IT-5.

Отчёты: `docs/tasks/ARCH-001/it1-report.md`, `it1-test-report.md`.

Следующая итерация: IT-2 — introspection + PostgreSQL CHECK-ридер + SPI диалектов.