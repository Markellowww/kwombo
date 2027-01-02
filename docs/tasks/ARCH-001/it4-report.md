# ARCH-001 / IT-4 — отчёт developer (generation)

Ветка: `feature/ARCH-001-it4-generation`. Дата: 2027-01-02.

## Что реализовано (kwombo-core)

`core.generation` (9 файлов):
- `ByTypeGenerators` — генерация по `sqlType` (не по nativeTypeName, урок №12):
  INTEGER/BIGINT/SMALLINT/TINYINT, NUMERIC/DECIMAL (scale), FLOAT/REAL/DOUBLE,
  VARCHAR/CHAR/TEXT (size, size=0 → cap 255), DATE/TIMESTAMP (последние 5 лет),
  TIME, BOOLEAN/BIT; fallback: bounded string / UUID-токен для OTHER.
- `HeuristicGenerators` — DataFaker по имени колонки (email/first_name/last_name/phone/address,
  case-insensitive), CHECK IN-list важнее эвристики, обрезка по size, детерминизм через seed контекста.
- `GeneratorRegistry` — приоритет override → эвристика → тип; кэш CHECK по ColumnMeta;
  UNIQUE (одиночный и составной, регистрация полной комбинации на последнем члене);
  WARN один раз на нераспознанный CHECK / неподдержанный тип.
- `UniquenessTracker` + `UniquenessExhaustedException` — лимит 20 попыток, без зависаний.
- `SimpleCheckParser` + `CheckRange` (sealed Range/InList) — `> >= < <= =`, BETWEEN, IN,
  `= ANY (ARRAY[...])`, AND-конъюнкции по одной колонке; строгие сравнения сужаются на 1 ulp
  scale литерала; конфликт → IllegalStateException; нераспознанное → null (fallback + WARN).
- `DefaultGenerationContext`, `package-info`.

Сопутствующие правки:
- `core.spi.GenerationContext` — добавлен `random()` (единый seeded источник случайности, AC-18),
  default-реализация сохраняет совместимость с IT-3-стабами.
- `core.checks.CheckGrammar` — точечные правки грамматики (после рефакторинга b833d2f).

Тесты `core.generation` (5 файлов): ByTypeGeneratorsTest, GeneratorRegistryTest,
SimpleCheckParserTest, UniquenessTrackerTest, GenerationTestSupport.

## Фикс clamp-семантики (данная сессия)

Предшественник прервался дважды, оставив незакоммиченный код; сборка падала на
`ByTypeGeneratorsTest.integerCheckRangeIsIntersectedWithTypeBounds`
(SMALLINT + `s >= 32760` → IllegalStateException).

Причина: `integralValue` брал дефолтный диапазон [-10000, 10000] как жёсткую основу и
пересекал его с CHECK — пересечение пусто, хотя CHECK ∩ type-bounds = [32760, 32767] валидно.

Исправленная семантика (единая для integral и decimal):
1. CHECK ∩ границы ТИПА — жёсткое пересечение; пусто → IllegalStateException (fail-fast).
2. Дефолтный диапазон [-10000, 10000] — лишь предпочтение: пересекается дополнительно,
   только если результат непуст; иначе генерация идёт в CHECK ∩ type-bounds.
3. `decimalValue`: тот же дефект исправлен согласованно (unscaled-единицы BigInteger);
   односторонний CHECK вне дефолта даёт вырожденную, но валидную точку на границе CHECK.
4. Попутно устранено long-переполнение span при BIGINT без CHECK
   (`randomLongBetween`: BigInteger для span > Long.MAX_VALUE; для «узких» доменов сохранён
   прежний single-nextLong draw — seeded-последовательности не меняются).

Добавлено 6 новых unit-тестов: CHECK ниже/выше дефолтного домена (int), BIGINT CHECK за
дефолтом и полный типовой диапазон без переполнения, decimal CHECK за дефолтом (>= и BETWEEN),
пустой decimal-домен на заданном scale → ISE.

## Проверки (фактические)

- `gradlew.bat :kwombo-core:test --no-daemon` — BUILD SUCCESSFUL.
- `gradlew.bat build --no-daemon --rerun-tasks` — BUILD SUCCESSFUL (45 tasks).
- `gradlew.bat integrationTest --no-daemon` — BUILD SUCCESSFUL (Testcontainers PG).

Числа по JUnit XML (`build/test-results/**/TEST-*.xml`):
- unit: **244 tests, 0 failures, 0 errors, 0 skipped** (32 suite-файла);
  из них generation: ByTypeGeneratorsTest 21, GeneratorRegistryTest 18,
  SimpleCheckParserTest 24, UniquenessTrackerTest 7 = 70; CheckGrammarTest 11.
- integration: **29 tests, 0 failures, 0 errors, 0 skipped**
  (PostgresIntrospectionIT 7, PostgresIntrospectionEdgeCasesIT 12, PostgresSandboxIT 10).

## AC IT-4 (по имеющимся тестам)

- **AC-14** (NOT NULL никогда null): PASS — `ac14NotNullColumnNeverYieldsNullAcrossAllTypes`
  (10 типов × 1000 генераций).
- **AC-15** (UNIQUE 500 различных; исчерпание домена из 2 значений — понятное исключение):
  PASS — `ac15UniqueEmailProduces500DistinctValues`, `ac15UniqueOverTwoValueCheckDomainFailsOnThirdRow`
  (+ составной UNIQUE: повтор членов в разных комбинациях, bounded exhaustion 2×2).
- **AC-16** (CHECK `>= 18`, BETWEEN, IN соблюдаются; нераспознанный → fallback + WARN):
  PASS — `ac16AgeGreaterOrEqual18IsHonored`, `ac16BetweenRangeIsHonored`, `ac16InListIsHonored`,
  `ac16UnrecognizedCheckFallsBackToTypeGeneration`, `conflictingChecksFailFastWithDiagnostics`.
- **AC-17** (override > эвристика; VARCHAR(10) ≤ 10; NUMERIC(10,2) scale ≤ 2):
  PASS — `ac17OverrideWinsOverEmailHeuristic`, `ac17Varchar10NeverExceedsTenCharacters`,
  `ac17Numeric10Scale2NeverExceedsScale2`.
- **AC-18** (одинаковый seed → идентичные значения): PASS — `ac18SameSeedProducesIdenticalRowValues`,
  `sameSeedReproducesTheWholeValueSequence`, `sameSeedSameSequencePerType`,
  `oneContextKeepsAdvancingTheRandomStream`.

## Прерывания предшественника

Две прерванные сессии: незакоммиченными остались generation main (9 классов) и test
(5 классов), правки GenerationContext/CheckGrammar; падающий тест
`integerCheckRangeIsIntersectedWithTypeBounds`. Данная сессия: фикс семантики,
+6 тестов, полная сборка и интеграционная регрессия зелёные, всё закоммичено.

## Исправления после tester (цикл 1/3)

Оба дефекта исправлены в `kwombo-core/.../core/generation/ByTypeGenerators.java`;
красные регрессионные тесты tester (`ByTypeGeneratorsEdgeCasesTest`) не менялись.

- **D1 — booleanValue, CHECK-диапазон**: `canBeTrue` смотрел только на `max`,
  `canBeFalse` только на `min`, поэтому BOOLEAN + CHECK `[2,3]` генерировал случайный
  boolean вместо fail-fast. Теперь значение допустимо, только если лежит в `[min,max]`
  (true=1, false=0): `canBeTrue = (min==null || min<=1) && (max==null || max>=1)`,
  `canBeFalse = (min==null || min<=0) && (max==null || max>=0)`; оба false →
  IllegalStateException «CHECK range excludes both boolean values».
  Тест: `booleanRangeExcludingBothValuesFailsFast`.
- **D2 — floatingValue, boxed-тип FLOAT/REAL**: тернарник `double : float` по JLS 15.25
  продвигался к double, и FLOAT/REAL упаковывались в Double. Заменён на if/else:
  DOUBLE → `Double`, FLOAT/REAL → `Float`.
  Тест: `doubleFloatAndRealDispatchToTheirJavaTypes`.

Проверки (фактические):
- `gradlew.bat :kwombo-core:test --tests "...ByTypeGeneratorsEdgeCasesTest" --no-daemon` — BUILD SUCCESSFUL.
- `gradlew.bat build integrationTest --no-daemon --rerun-tasks` — BUILD SUCCESSFUL (54 tasks).
- По JUnit XML: unit **299 tests, 0 failures, 0 errors, 0 skipped** (35 suite-файлов);
  integration **29 tests, 0 failures, 0 errors, 0 skipped** (3 suite-файла).

## Исправления после ревью (цикл 2/3)

Прерванная сессия предшественника оставила незакоммиченными основную часть правок
(main-код всех 7 пунктов + 14 тестов); данная сессия проверила diff, добавила
5 недостающих тестов и довела до коммита. Статус по пунктам:

- **MAJOR-1 — UniquenessTracker, нормализация BigDecimal** (было сделано, проверено):
  `normalize()` со `stripTrailingZeros()` на И lookup, И register — UNIQUE на NUMERIC
  ловит 1.0 == 1.00 == 1E+0 в обе стороны, включая составные комбинации; null-tolerant
  копия сохранена. Тесты: `bigDecimalsOfDifferentScaleRepresentTheSameUniqueValue`,
  `scaleNormalizationAppliesToCompositeMembersAndBothDirections`,
  `uniqueNumericWithInCheckRecognizesDuplicatesAcrossScales` (исчерпание домена из 2 значений).
- **MAJOR-2 — TIMESTAMP/TIME, распознанный числовой CHECK** (было сделано, проверено):
  выбран вариант WARN (не epoch-days): числовые границы на TIMESTAMP/TIME единице-неоднозначны,
  `GeneratorRegistry.checkRangeFor` сбрасывает такое сужение с одним WARN на колонку
  (кэш по ColumnMeta) и генерирует по типу; `timestampValue`/`timeValue` документированы.
  DATE по-прежнему трактует числа как epoch-days. Тесты:
  `numericCheckOnTimestampIsIgnoredWithWarnNotSilently`, `numericCheckOnTimeIsIgnoredWithWarnNotSilently`.
- **MINOR-3 — merge Range+InList** (было сделано, дополнено тестами): пересечение вместо
  сброса обоих — список фильтруется границами (compareTo, scale-insensitive); пустое
  пересечение → IllegalStateException. Добавлены тесты на обратный порядок
  (`inListFirstThenRangeIsIntersectedToo`) и строковый список против числового Range —
  fail-fast, а не молчаливый возврат нефильтрованного списка
  (`rangeExcludingEveryStringInListValueFailsFast`); базовые:
  `mixedRangeAndInListChecksAreIntersectedNotDropped`, `rangeExcludingEveryInListValueFailsFast`.
- **MINOR-4 — integral InList вне границ типа** (было сделано, проверено): clamp удалён,
  IllegalStateException «does not fit type» (40000 в SMALLINT больше не становится 32767).
  Тесты: `smallintInListValueOutsideTypeBoundsFailsFastInsteadOfClamping`,
  `integralInListValueInsideTypeBoundsIsReturnedAsIs`.
- **MINOR-5 — SimpleCheckParser, '::' вне кавычек** (было сделано, проверено):
  `indexOfCastOutsideQuotes` сканирует с учётом строковых литералов и SQL-escape `''`;
  `'a::b'` не режется, настоящий каст после литерала по-прежнему снимается.
  Тест: `doubleColonInsideStringLiteralIsNotACast` (4 сценария).
- **MINOR-6 — boolean IN-ветка** (было сделано, дополнено тестами): truthy() удалён;
  домен фильтруется по допустимости (0 → только false, 1 → только true), IN (0,1) даёт
  оба значения, IN (2,3) → IllegalStateException. Добавлены тесты
  `booleanInListWithZeroOnlyAlwaysYieldsFalse`, `booleanInListWithOneOnlyAlwaysYieldsTrue`;
  базовые: `booleanInListZeroAndOneAllowsBothValues`, `booleanInListWithoutZeroOrOneFailsFast`.
- **MINOR-7 — plan.md §3.3** (было сделано, проверено): добавлена строка `core.checks`
  (`CheckGrammar`, только JDK; потребители introspection, generation); зависимости
  `core.introspection` и `core.generation` дополнены `checks`.

Проверки (фактические):
- `gradlew.bat :kwombo-core:test --no-daemon` — BUILD SUCCESSFUL.
- `gradlew.bat build integrationTest --no-daemon --rerun-tasks` — BUILD SUCCESSFUL (54 tasks).
  Первый прогон упал на инициализации Testcontainers (Docker Desktop не был запущен);
  после запуска Docker Desktop повторный прогон полностью зелёный.
- По JUnit XML (`build/test-results/**/TEST-*.xml`):
  unit **319 tests, 0 failures, 0 errors, 0 skipped** (35 suite-файлов);
  integration **29 tests, 0 failures, 0 errors, 0 skipped** (3 suite-файла).
  Прирост +20 к циклу 1 (14 тестов предшественника + 5 данной сессии + 1 переписанный
  вместо удалённого `mixedRangeAndInListChecksFallBackToTypeGeneration`, семантика которого
  заменена пересечением). Generation-наборы: ByTypeGeneratorsEdgeCasesTest 29,
  GeneratorRegistryEdgeCasesTest 19, SimpleCheckParserTest 32, UniquenessTrackerTest 11.