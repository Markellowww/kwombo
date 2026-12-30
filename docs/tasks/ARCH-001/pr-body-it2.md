## ARCH-001 IT-2 — JDBC introspection + dialect SPI + PostgreSQL CHECK reader

Третья итерация по одобренному плану (`docs/tasks/ARCH-001/plan.md`, §3.3 / §4.1 / §4.2 / IT-2).

### Что внутри
- **core.spi**: `SqlDialect` (полный контракт §4.1, default-методы для IT-6), `CheckConstraintReader`,
  `DialectRegistry` (ServiceLoader + GenericDialect fallback + WARN), `NoOpCheckConstraintReader`.
- **core.introspection**: `JdbcSchemaIntrospector` — tables/columns/PK (KEY_SEQ)/составные FK
  (группировка по FK_NAME, синтетическое имя при null — R8)/UNIQUE (без PK-индекса)/CHECK через диалект;
  второй проход incomingFks; инвариант FK; детерминированные сортировки.
- **dialect-postgres**: `PostgresDialect`, `PostgresCheckConstraintReader`
  (pg_constraint contype='c', **фильтр схемы через pg_namespace** — баг roadmap исправлен),
  ServiceLoader-регистрация.
- Атрибуция CHECK к колонке: литерал-only грамматика (числа/строки/касты, PG ANY-ARRAY формы);
  multi-column/сложные → WARN, не атрибутируются (§4.2).

### Ревью-фиксы (цикл 1/3)
- **F1**: escapePattern через getSearchStringEscape + exact post-filter — `_`/`%` в именах не смешивают таблицы.
- **F2**: BETWEEN/IN/ANY принимают только литералы — multi-column CHECK больше не атрибутируется молча.
- **F3**: getColumns ровно 1 раз на таблицу. **F4**: граница слова CHECK (checkout не съедается).
- **F5**: exact-match имён сначала, case-fallback только при единственном кандидате.

### Проверки
- **146 тестов, 0 failures** (117 unit + 29 integration на живом Testcontainers PG 16).
- AC-5 PASS (полная матрица 44 колонок × 11 таблиц), AC-6 PASS (составной FK/self-ref/зеркальные incoming),
  AC-7 PASS (5 CHECK атрибутированы точно, NOT NULL не попал, изоляция схем), AC-8 PASS (NoOp fallback + WARN).
- Reviewer: **APPROVED** после фиксов.

Отчёты: `docs/tasks/ARCH-001/it2-report.md`, `it2-test-report.md`.

Следующая итерация: IT-3 — граф зависимостей (DependencyGraph, циклы, deferred FK).