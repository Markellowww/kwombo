## ARCH-001 IT-4 — генерация значений

Пятая итерация по одобренному плану (`docs/tasks/ARCH-001/plan.md`, §3.3 / IT-4, AC-14…AC-18).

### Что внутри
- **core.generation**: `ByTypeGenerators` (INTEGER/BIGINT/SMALLINT/TINYINT, VARCHAR/CHAR/TEXT,
  DATE/TIMESTAMP/TIME, BOOLEAN, NUMERIC/DECIMAL, FLOAT/REAL/DOUBLE — опора на sqlType),
  `HeuristicGenerators` (DataFaker: email/first_name/last_name/phone/address, case-insensitive),
  `GeneratorRegistry` (приоритет override → эвристика → тип; seed-детерминизм),
  `UniquenessTracker` (бюджет 20 попыток → `UniquenessExhaustedException`; нормализация BigDecimal),
  `SimpleCheckParser` + `CheckRange` (Range / InList; >, >=, <, <=, BETWEEN, IN).
- **core.checks.CheckGrammar** — общая грамматика литералов с introspection
  (typmod/paren касты, BETWEEN-aware AND split); план §3.3 дополнен.
- Clamp-семантика: CHECK ∩ type-bounds — жёсткое ограничение (пусто → ISE),
  дефолтный диапазон [-10000, 10000] — лишь предпочтение; BIGINT span без переполнения.

### Ревью-фиксы (2 цикла)
- Цикл 1 (tester): D1 boolean CHECK-домен (обе границы), D2 FLOAT/REAL → Float (JLS тернарник).
- Цикл 2 (reviewer): MAJOR-1 stripTrailingZeros в UNIQUE (1.0 == 1.00);
  MAJOR-2 TIMESTAMP/TIME числовой CHECK → WARN + type-fallback (DATE epoch-days сохранён);
  MINOR: Range∩InList пересечение вместо сброса, ISE вместо clamp на out-of-type IN,
  '::' вне кавычек, boolean IN-фильтрация 0/1, core.checks в плане.

### Проверки
- **360 тестов, 0 failures** (331 unit + 29 integration, регрессия IT-2/IT-3 зелёная).
- AC-14…AC-18 PASS: NOT NULL ×1000 без null; UNIQUE 500 различных + исчерпание домена;
  CHECK-паттерны соблюдаются, нераспознанный → fallback+WARN; override/size/scale;
  seed → идентичные последовательности.
- Reviewer: **APPROVED**. MINOR-A/B (InList∩InList scale, temporal-guard порядок) — бэклог IT-5.

Отчёты: `docs/tasks/ARCH-001/it4-report.md`, `it4-test-report.md`.

Следующая итерация: IT-5 — планировщик InsertPlan (FK-подстановка, ONE_SHARED/ONE_PER_CHILD, DeferredUpdate).