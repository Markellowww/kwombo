# ARCH-001 / IT-4 — отчёт tester (generation)

Ветка: `feature/ARCH-001-it4-generation`. Дата: 2027-01-02.

СТАТУС: **DONE** — повторный прогон цикл 2/3 (HEAD ccf5272) зелёный, все 7 пунктов ревью закрыты.
История: первичный прогон (c869728) NEEDS_FIX → цикл 1/3 (cd8f710) DONE → ревью NEEDS_FIX
(2 MAJOR + 5 MINOR) → данный повторный прогон цикла 2/3.

## Повторный прогон цикл 2/3 (HEAD ccf5272)

### ПРОВЕРЕНО (фактические команды)

1. `gradlew.bat :kwombo-core:test --tests "...ReviewCycle2RegressionGapsTest" --no-daemon` —
   первый прогон: 12 тестов, 1 падение — ошибка МОЕГО теста (арифметика домена: NUMERIC(5,2) +
   `BETWEEN 1 AND 2` содержит 101 значение, а не 2); исправлен домен на `BETWEEN 1.00 AND 1.01`.
   Повторный — BUILD SUCCESSFUL, 12/0.
2. `gradlew.bat build integrationTest --no-daemon --rerun-tasks` — **BUILD SUCCESSFUL in 1m 6s**,
   54 tasks executed. Docker доступен (Server 29.8.2), Testcontainers PG живьём.

Фактические числа по JUnit XML (агрегация `build/test-results/**/TEST-*.xml` всех модулей):
- **unit: 331 tests / 0 failures / 0 errors / 0 skipped** (36 suite-файлов) =
  319 заявленных developer + 12 моих новых;
- **IT: 29 / 0 / 0 / 0** (3 файла: PostgresIntrospectionIT 7, PostgresIntrospectionEdgeCasesIT 12,
  PostgresSandboxIT 10) — заявление developer подтверждено, регрессий нет.

Generation-сюиты: ByTypeGeneratorsTest 21 ✓, ByTypeGeneratorsEdgeCasesTest 29 ✓,
GeneratorRegistryTest 18 ✓, GeneratorRegistryEdgeCasesTest 19 ✓, HeuristicGeneratorsTest 15 ✓,
SimpleCheckParserTest 32 ✓, UniquenessTrackerTest 11 ✓, ReviewCycle2RegressionGapsTest 12 ✓ (новый).

### СДЕЛАНО

Новый тестовый файл (только `src/test/`, основной код не менялся):
`kwombo-core/src/test/java/io/github/markellowww/kwombo/core/generation/ReviewCycle2RegressionGapsTest.java`
— 12 тестов на пробелы покрытия фиксов цикла 2:
- DATE epoch-days через **GeneratorRegistry** (не только прямой вызов ByTypeGenerators —
  WARN-ветка TIMESTAMP/TIME не должна задеть DATE);
- TIMESTAMP_WITH_TIMEZONE / TIME_WITH_TIMEZONE — та же WARN+fallback семантика, что у базовых типов;
- Range∩InList: включительность обеих границ ([5,10] ∩ {4,5,10,11} → {5,10}),
  scale-insensitive фильтрация (Range scale 2 vs IN scale 0), ISE на пустое пересечение
  в порядке InList→Range (обратный к покрытому);
- MINOR-4 для INTEGER (3000000000) и TINYINT (200) — ISE «does not fit type»;
  граничные TINYINT (-128, 127) проходят без искажения;
- MAJOR-1 end-to-end через registry: UNIQUE + NUMERIC(5,2) CHECK-диапазон из 2 представимых
  значений (1.00/1.01) — 2 строки различны, 3-я → UniquenessExhaustedException;
- спорный ISE: строковый IN vs числовой Range → ISE в ОБОИХ порядках constraint'ов;
  симметричный числовой случай IN∩Range фильтрует ({2,3}).

### Вердикт по 7 пунктам ревью (проверено кодом + тестами, не по отчёту developer)

1. **MAJOR-1 — FIXED.** `UniquenessTracker.normalize()` вызывается и в `isUnique`, и в `register`;
   `stripTrailingZeros()` для BigDecimal-элементов, null-tolerant копия сохранена
   (`Collections.unmodifiableList(new ArrayList<>(...))`, не `List.copyOf`).
   Тесты: register scale 1 → lookup scale 2 и наоборот, составные комбинации, 100 vs 1E+2,
   UNIQUE+NUMERIC IN-домен из 2 значений исчерпывается на 3-й строке; мой новый тест — то же
   для CHECK-**диапазона** (ранее покрыт только IN-путь).
2. **MAJOR-2 — FIXED (WARN-вариант).** `GeneratorRegistry.checkRangeFor`: распознанное сужение на
   TIMESTAMP/TIMESTAMP_WITH_TIMEZONE/TIME/TIME_WITH_TIMEZONE сбрасывается с `log.warn` (один раз
   на ColumnMeta благодаря кэшу) — не молчаливое игнорирование. `timestampValue`/`timeValue`
   документируют решение и генерируют по типу. DATE НЕ затронут: epoch-days сохранён
   (проверено и через registry моим новым тестом — 200 значений в окне CHECK, >1 уникальной даты).
   WARN проверен чтением кода (slf4j-simple, захват лога невозможен без смены зависимостей — вне роли).
3. **MINOR-3 — FIXED.** `merge` Range+InList: список фильтруется границами через `compareTo`
   (scale-insensitive), пусто → ISE с именем constraint'а. Оба порядка покрыты:
   Range→InList (`mixedRangeAndInListChecksAreIntersectedNotDropped`, {5,6} достижимы),
   InList→Range (`inListFirstThenRangeIsIntersectedToo`, {4,5}); пустое пересечение → ISE
   (`rangeExcludingEveryInListValueFailsFast` + мой обратный порядок). Мои новые тесты добавили
   включительность границ и cross-scale фильтрацию.
4. **MINOR-4 — FIXED.** `integralValue`: clamp удалён, `picked < typeMin || picked > typeMax` →
   ISE «does not fit type». SMALLINT 40000 → ISE, 32767 → as-is; мои новые: INTEGER 3000000000 → ISE,
   TINYINT 200 → ISE, TINYINT {-128,127} → оба достижимы без искажения.
5. **MINOR-5 — FIXED.** `indexOfCastOutsideQuotes` сканирует посимвольно с toggle по `'`
   (SQL-escape `''` переключает дважды — остаётся внутри литерала); `'a::b'` цел, настоящий каст
   после литерала снимается, `'a''::''b'` → `a'::'b`. Тест `doubleColonInsideStringLiteralIsNotACast`
   (4 сценария) зелёный.
6. **MINOR-6 — FIXED.** boolean IN: truthy() удалён, домен фильтруется по допустимости
   (`compareTo(ONE/ZERO) == 0` для чисел; true/t/y, false/f/n для строк). IN (0) → только false ×50,
   IN (1) → только true ×50, IN (0,1) → оба достижимы ×100, IN (2,3) → ISE. Все 4 сценария зелёные.
7. **MINOR-7 — FIXED.** plan.md §3.3: строка `core.checks` (CheckGrammar, только JDK; потребители
   introspection, generation) присутствует; зависимости `core.introspection` и `core.generation`
   включают `checks`. Проверено чтением файла.

### Вердикт по спорному решению: строковый IN vs числовой Range → ISE

**Приемлемый fail-fast, не регрессия.** Обоснование:
- Семантика «нераспознанное → fallback + WARN» относится к НЕраспознанным паттернам
  (AC-16, `parse` → null). Здесь оба constraint'а РАСПОЗНАНЫ, но их пересечение пусто:
  строковый элемент не может удовлетворить числовое сравнение в трактовке парсера.
  Это тот же класс, что Range∩Range пусто и IN∩IN пусто — оба уже давали ISE до цикла 2.
- Прежнее поведение было хуже обеих альтернатив: merge возвращал null → молчаливый сброс
  ОБОИХ распознанных CHECK без WARN — генерация нарушала как минимум строковый IN.
- Возврат нефильтрованного строкового списка (как делает код для не-BigDecimal элементов)
  тоже нарушал бы Range; ISE — единственная ветка, не производящая заведомо невалидных данных.
- Реалистичность сценария низка: `status >= 0 AND status IN ('NEW','DONE')` на VARCHAR —
  вырожденный CHECK (в PG такое сравнение вообще не пройдёт без каста). Fail-fast с диагностикой
  (имя колонки и constraint'а) лучше тихой генерации мусора.
- Оговорка (наблюдение, не блокер): для колонки OTHER/непроверенных типов теоретически возможен
  легитимный «numeric-looking string» CHECK, где ISE строже необходимого; для курсовой
  (PG/MySQL/Oracle, простые паттерны) приемлемо. Поведение симметрично в обоих порядках
  constraint'ов (проверено моим тестом `stringInVsNumericRangeFailsFastInBothCheckOrders`).

### Регрессия AC-14…AC-18 + IT-2 атрибуция — PASS

- AC-14: `ac14NotNullColumnNeverYieldsNullAcrossAllTypes` (10 типов × 1000) ✓ + edge-наборы.
- AC-15: 500 различных email; UNIQUE+CHECK 2 значения → исключение на 3-й строке; составной
  UNIQUE; бюджет ровно 20 попыток; параллельные прогоны изолированы (CountDownLatch, без sleep) ✓.
  Новый кросс-scale range-вариант исчерпания ✓.
- AC-16: `>= 18` / BETWEEN / IN × 1000 ✓; нераспознанный → fallback ✓; конфликты → ISE ✓;
  TIMESTAMP/TIME распознанный числовой CHECK → WARN+fallback (новое поведение цикла 2) ✓.
- AC-17: override > эвристика, VARCHAR(10) ≤ 10, NUMERIC(10,2) scale ≤ 2 ✓.
- AC-18: одинаковый seed → идентичные строки и последовательности (в т.ч. 4 параллельных прогона) ✓.
- IT-2 атрибуция: CheckColumnAttributionTest 18/18 ✓ (unit), PostgresIntrospectionIT 7 ✓ +
  PostgresIntrospectionEdgeCasesIT 12 ✓ (живой PG) — общая грамматика CheckGrammar не сломана
  (CheckGrammarTest 11 ✓).

### Наблюдения (не блокеры, для IT-5/6 и reviewer)

- `merge` InList∩InList использует `retainAll` → `BigDecimal.equals` (scale-SENSITIVE):
  два CHECK `IN (1.0)` и `IN (1.00)` на одной колонке дадут ложный ISE «no common value»,
  хотя числа равны. Range∩InList в том же методе сравнивает через compareTo — несогласованность.
  Сценарий экзотический (два IN-CHECK с разными scale одних чисел); MAJOR-1 касался только
  UniquenessTracker. Рекомендация: нормализовать и здесь (IT-5 или точечный фикс).
- `SimpleCheckParser.parseConjunction`: смешение IN и сравнений в ОДНОМ выражении по-прежнему
  → null (fallback без сужения), тогда как два ОТДЕЛЬНЫХ constraint'а пересекаются в merge.
  Задокументировано тестом `mixedInAndComparisonConjunctionIsUnsupported` — осознанное упрощение,
  согласовать полноту в IT-5+.
- WARN по-прежнему проверяется чтением кода (slf4j-simple без list-аппендера) — рекомендация
  из цикла 1 остаётся.
- Прежние риски (precision вне дефолтного домена, вырожденный односторонний decimal CHECK,
  date-литералы в парсере, контракт составного UNIQUE для планировщика) — без изменений, IT-5/6/8.

### Коммит

Новый тестовый файл и дополнение отчёта закоммичены в `feature/ARCH-001-it4-generation`
(без push/merge, ветка не переключалась).

---

## Повторный прогон после фиксов D1/D2 (цикл 1/3, HEAD cd8f710) — история

### ПРОВЕРЕНО

`gradlew.bat build integrationTest --no-daemon --rerun-tasks` — **BUILD SUCCESSFUL in 46s**,
54 tasks executed. Фактические числа по JUnit XML (агрегация всех модулей):
- **unit: 304 tests / 0 failures / 0 errors / 0 skipped** (35 файлов; 299 прежних + 5 новых граничных D1);
- **IT: 29 / 0 / 0 / 0** (3 файла, Testcontainers PG) — заявление developer подтверждено с учётом +5.

### Вердикт D1 — FIXED (проверено кодом и тестами)

`ByTypeGenerators.booleanValue` теперь проверяет ОБЕ границы для каждого значения:
`canBeTrue = (min==null || min<=1) && (max==null || max>=1)`, симметрично `canBeFalse` для 0.
Граничные случаи (все зелёные, `ByTypeGeneratorsEdgeCasesTest`, +5 новых тестов):
- `[0,0]` → только false (`booleanSingletonRangeZeroYieldsOnlyFalse`, ×20);
- `[1,1]` → только true (`booleanSingletonRangeOneYieldsOnlyTrue`, ×20);
- `[0,1]` → оба значения достижимы (`booleanRangeZeroToOneAllowsBothValues`, ×100);
- `[2,3]` → ISE (`booleanRangeExcludingBothValuesFailsFast` — прежний красный тест, теперь зелёный);
- `[-5,-1]` → **ISE, а не «только false»** (`booleanRangeEntirelyNegativeExcludesBothValuesFailsFast`).
  Отклонение от формулировки поручения обосновано: диапазон не содержит ни 0, ни 1, генерация любого
  boolean нарушила бы CHECK; ISE — семантика, заявленная в самом коде («excludes both boolean values»).
  «Только false» корректно для `[-5,0]` — покрыто отдельным тестом `booleanRangeNegativeToZeroYieldsOnlyFalse`.

### Вердикт D2 — FIXED (проверено кодом и тестами)

`ByTypeGenerators.floatingValue`: тернарник заменён на if/else с раздельными return —
f2d-продвижение (JLS 15.25) устранено. `doubleFloatAndRealDispatchToTheirJavaTypes` (прежний красный)
зелёный: DOUBLE → `Double`, FLOAT → `Float`, **REAL → `Float`** (все три проверены в одном тесте).

### Регрессия AC-14…AC-18 — PASS

Все 55 тестов первичного прогона + прежние сюиты зелёные без изменений тестов:
ByTypeGeneratorsTest 21 ✓, ByTypeGeneratorsEdgeCasesTest 23 ✓ (18+5), GeneratorRegistryTest 18 ✓,
GeneratorRegistryEdgeCasesTest 13 ✓ (включая 4 параллельных прогона, UNIQUE-исчерпание, null-аргументы),
HeuristicGeneratorsTest 15 ✓, SimpleCheckParserTest 31 ✓, UniquenessTrackerTest 9 ✓,
CheckGrammarTest 11 ✓, CheckColumnAttributionTest (IT) 18 ✓. Фикс-коммит cd8f710 менял только
`ByTypeGenerators.java` (+ отчёт developer) — тесты не подгонялись под фикс.

Риски из первичного прогона (precision вне дефолтного домена, вырожденный односторонний decimal CHECK,
WARN без захвата лога, date-литералы в парсере) остаются рекомендациями на IT-5/6/8 — не блокеры IT-4.

---

## Первичный прогон (HEAD c869728) — история, NEEDS_FIX (закрыт)

## СДЕЛАНО

Новые тесты (только `src/test/`):
- `kwombo-core/src/test/java/io/github/markellowww/kwombo/core/generation/HeuristicGeneratorsTest.java` — 15 тестов:
  case-insensitive паттерны email/first_name/last_name/phone/address (подчёркивание и camelCase),
  только строковые типы, CHECK IN подавляет эвристику, форма значений (@/цифры/непустые),
  обрезка faker-значений под VARCHAR(5)/VARCHAR(1), size=0 → cap 255, seeded-последовательности,
  один контекст продвигает поток, seed=null работает.
- `.../generation/GeneratorRegistryEdgeCasesTest.java` — 13 тестов:
  коллизия UNIQUE → перегенерация (счётчик вызовов override: 1+2 коллизии+1 принятый),
  постоянная коллизия → ровно MAX_ATTEMPTS=20 попыток и `UniquenessExhaustedException`,
  бюджет попыток на 3-значном CHECK-домене (исчерпание на 4-й строке, ровно 20 draw),
  4 параллельных независимых прогона с одним seed → идентичные последовательности и изолированные
  трекеры (CountDownLatch, без sleep), seed=null (валидность + недетерминированность),
  пересекающиеся CHECK (Range∩Range, IN∩IN, несовместимые IN → ISE, Range+IN → fallback),
  изоляция CHECK-кэша между одноимёнными колонками разных таблиц, null-аргументы → NPE.
- `.../generation/ByTypeGeneratorsEdgeCasesTest.java` — 18 тестов:
  TIMESTAMP окно 5 лет, TIMESTAMP_WITH_TIMEZONE, DATE CHECK как epoch-days (задокументированное
  best-effort), вырожденный DATE-диапазон = один день, инвертированный Range → IAE,
  BOOLEAN покрытие {true,false}, сужение >=1 / <=0 / IN(0), BIT, **диапазон [2,3] → ISE (дефект D1)**,
  singleton IN для VARCHAR/INTEGER/NUMERIC, **FLOAT/REAL → Float (дефект D2)**, DOUBLE, float CHECK,
  TIME границы, BINARY fallback ≤ size, OTHER + IN, null-аргументы.
- `SimpleCheckParserTest` +7: singleton IN, дубликаты IN (сохраняются как есть), пересечение IN-конъюнкции,
  избыточные сравнения, «портящий» конъюнкт, пустая строка → fallback, запятая внутри строкового литерала.
- `UniquenessTrackerTest` +2: null-аргументы → NPE, идемпотентная повторная регистрация.

Итого **+55 тестов** (244 → 299 unit). Основной код не менялся.

## ПРОВЕРЕНО (фактические команды и числа по JUnit XML)

1. `gradlew.bat build integrationTest --no-daemon --rerun-tasks` (до правок, HEAD c869728) —
   BUILD SUCCESSFUL; XML: **unit 244/0 failures/0 errors/0 skipped (32 файла), IT 29/0/0/0 (3 файла)** —
   заявление developer подтверждено.
2. `gradlew.bat :kwombo-core:test --no-daemon` (после добавления) — 232 core-теста, 4 падения;
   2 — ошибки моих тестов (арифметика вызовов/домена), исправлены в тестах; 2 — дефекты кода (ниже).
3. `gradlew.bat build integrationTest --no-daemon --rerun-tasks --continue` (финальный) —
   BUILD FAILED (`:kwombo-core:test`); XML: **unit 299 tests / 2 failures / 0 errors / 0 skipped (35 файлов),
   IT 29/0/0/0** — интеграционная регрессия (Testcontainers PG) полностью зелёная.

Разбивка generation-сюит (финал): ByTypeGeneratorsTest 21 ✓, ByTypeGeneratorsEdgeCasesTest 18 (2 ✗),
GeneratorRegistryTest 18 ✓, GeneratorRegistryEdgeCasesTest 13 ✓, HeuristicGeneratorsTest 15 ✓,
SimpleCheckParserTest 31 ✓, UniquenessTrackerTest 9 ✓. CheckGrammarTest 11 ✓,
CheckColumnAttributionTest (IT-2) ✓ — регрессия общей грамматики отсутствует.

## AC IT-4 (проверено по существу тестов, не по отчёту developer)

- **AC-14 — PASS.** `ac14NotNullColumnNeverYieldsNullAcrossAllTypes`: 10 типов × 1000 генераций через
  `GeneratorRegistry.generate` (INTEGER/BIGINT/SMALLINT/NUMERIC/BOOLEAN/DATE/TIMESTAMP/VARCHAR/email-эвристика/OTHER).
  Покрытие неполное по мелким типам (TINYINT/CHAR/TIME/FLOAT отдельно не в этом тесте) — закрыто моими
  edge-тестами (BIT, TIME, REAL/DOUBLE, BINARY-fallback, seed=null × 100). Null не встретился нигде.
- **AC-15 — PASS.** 500 различных email; UNIQUE+CHECK из 2 значений → исключение на 3-й строке
  (`assertTimeoutPreemptively` 10 c, сообщение содержит constraint/колонку/лимит 20); составной UNIQUE:
  100 различных комбинаций с повторяющимися членами + bounded exhaustion 2×2. Дополнительно проверено:
  коллизия → именно перегенерация (не молчаливый дубль), бюджет ровно 20 попыток, изоляция трекеров
  при параллельных прогонах.
- **AC-16 — PASS.** `age >= 18`, BETWEEN 0..100, IN ('NEW','DONE') × 1000 каждый; нераспознанный CHECK →
  fallback по типу (генерация не падает). WARN логируется в коде (`GeneratorRegistry.checkRangeFor`,
  `merge`, `warnUnsupportedTypeOnce`) — проверено чтением; захват лог-аппендера не делал (в проекте нет
  logback/list-аппендера, только slf4j-simple). Конфликтующие CHECK → ISE с диагностикой.
- **AC-17 — PASS.** Override побеждает email-эвристику; VARCHAR(10) ≤ 10 (эвристика и plain × 500);
  NUMERIC(10,2): scale ≤ 2 и целая часть ≤ 8 знаков × 1000. Дополнительно: обрезка faker-значений
  под VARCHAR(5)/VARCHAR(1), size=0 → 255.
- **AC-18 — PASS.** Одинаковый seed → идентичная строка (5 колонок, включая эвристики и DATE) И целые
  последовательности (200 значений; 100 на тип; 100 через faker); один контекст продвигает поток;
  разные seed → разные значения; 4 параллельных прогона с одним seed → идентичны эталону.

## ДЕФЕКТЫ (NEEDS_FIX, основной код не правил)

### D1: BOOLEAN + CHECK-диапазон, исключающий оба значения, молча генерирует случайный boolean
- Файл: `kwombo-core/src/main/java/io/github/markellowww/kwombo/core/generation/ByTypeGenerators.java`,
  строки 256–267 (`booleanValue`).
- Шаги: колонка BOOLEAN, `CheckRange.Range(2, 3)` (например CHECK `flag BETWEEN 2 AND 3`);
  `ByTypeGenerators.generate(...)`.
- Ожидалось: `IllegalStateException` — ветка «CHECK range excludes both boolean values» (строка 264)
  написана именно для этого.
- Получено: случайный true/false, нарушения CHECK; ISE не брошен.
- Причина: `canBeTrue` смотрит только на `max`, `canBeFalse` только на `min`. Для [2,3]:
  `canBeTrue = 3 >= 1 = true`, `canBeFalse = 2 <= 0 = false` → ветка «force true», хотя 1 ∉ [2,3].
  Симметрично диапазон вроде [-3,-2] даст «force false», хотя 0 ∉ диапазона. Каждая граница должна
  проверяться с ОБЕИХ сторон: `canBeTrue = (min == null || min <= 1) && (max == null || max >= 1)`,
  `canBeFalse = (min == null || min <= 0) && (max == null || max >= 0)`.
- Падающий тест: `ByTypeGeneratorsEdgeCasesTest.booleanRangeExcludingBothValuesFailsFast` (строка 136).

### D2: JDBCType.FLOAT и REAL возвращаются как Double, а не Float (скрытый f2d-баг тернарника)
- Файл: `kwombo-core/src/main/java/io/github/markellowww/kwombo/core/generation/ByTypeGenerators.java`,
  строки 226–229 (`floatingValue`), конкретно строка 228:
  `return column.sqlType() == JDBCType.DOUBLE ? decimal.doubleValue() : decimal.floatValue();`
- Шаги: колонка `sqlType = FLOAT` (или `REAL`), `ByTypeGenerators.generate(...)`.
- Ожидалось: `Float` (JDBC-маппинг FLOAT/REAL → 4-байтовый float; ветка `.floatValue()` в коде
  написана именно для этого).
- Получено: `java.lang.Double` для обоих типов. Воспроизведено стабильно, подтверждено диагностикой
  временным тестом (удалён) и javap скомпилированного класса:
  `29: invokevirtual BigDecimal.floatValue:()F; 32: f2d; 33: invokestatic Double.valueOf:(D)...`
- Причина (JLS 15.25, numeric conditional expression): ветки тернарника имеют примитивные типы
  `double` и `float` → бинарное числовое продвижение приводит ВСЮ условную операцию к `double`;
  javac вставляет `f2d` на float-ветке, результат всегда упаковывается в `Double`.
  Ветка `.floatValue()` семантически недостижима как `Float`.
- Возможный фикс (developer): явная упаковка веток —
  `return column.sqlType() == JDBCType.DOUBLE ? (Object) decimal.doubleValue() : (Object) decimal.floatValue();`
  либо if/else с раздельными return.
- Падающий тест: `ByTypeGeneratorsEdgeCasesTest.doubleFloatAndRealDispatchToTheirJavaTypes` (строка 189).
- Риск: потребитель (IT-6 export/binding), ожидающий Float для REAL/FLOAT-колонки, получит
  ClassCastException; значения Double несут ложную точность для 4-байтового типа.

> Примечание tester: оба теста оставляю КРАСНЫМИ как регрессию — после фикса developer'ом
> они должны позеленеть без изменения тестов.

## ВЕРДИКТ ПО НАБЛЮДЕНИЯМ DEVELOPER'А

1. **Односторонний decimal CHECK вне дефолта схлопывается в точку** (`amount >= 20000` → всегда
   20000.00): для IT-4 **приемлемо** — все значения удовлетворяют CHECK (буква AC-16 соблюдена),
   fail-fast semantics согласована с integral. Но это вырожденное распределение: для UNIQUE-колонки
   с таким CHECK вторая строка неизбежно исчерпается. Рекомендация: задокументировать в IT-5
   (планировщик должен предупреждать) и расширить открытую сторону до границы типа в IT-5/6.
   Тест `decimalCheckBeyondDefaultDomainIsHonored` проверяет только принадлежность CHECK — не блокирует.
2. **Precision не проверяется** (NUMERIC(10,2) может получить 10 целых знаков при BIGINT-подобных
   CHECK-диапазонах; в дефолтном домене [-10000,10000] precision-safe): для IT-4 приемлемо
   (AC-17 требует только scale), **задокументировано для IT-5/6**: перед вставкой в PG значение
   вне precision даст ошибку БД. Дефолтный домен и типовой AC-17-тест это не задевают
   (проверено: `ac17Numeric10Scale2NeverExceedsScale2` зелёный, 1000 итераций).

## РИСКИ И ВОПРОСЫ

- WARN для нераспознанного CHECK / неподдержанного типа проверен чтением кода, не захватом лога
  (slf4j-simple без list-аппендера). Если нужен строгий ассерт на WARN — добавить тестовый binding
  в IT-5+ (вне моей роли менять зависимости).
- DATE CHECK с числовыми границами трактуется как epoch-days (best-effort, задокументировано в коде);
  реальные PG CHECK на DATE обычно содержат `DATE '...'` — такие выражения не парсятся → fallback.
  Покрыть date-литералы в SimpleCheckParser — кандидат на IT-5/8.
- Составной UNIQUE требует генерации членов в порядке constraint'а и очистки row view между строками
  (контракт задокументирован в GeneratorRegistry) — планировщик IT-5 обязан это соблюдать;
  row-level backtracking при исчерпании — тоже IT-5.
- Параллельные запросы покрыты на уровне «независимый прогон на поток» (контракт IT-4: один
  контекст/трекер на run, не thread-safe). Разделяемый между потоками контекст контрактом не
  поддержан — тестировать его как обязательное поведение было бы выдумкой требований.
- `HeuristicGenerators.FAKER_CACHE` — статический WeakHashMap с identity-ключами; при параллельных
  прогонах проверено (4 потока, зелёно), утечек в тестах не наблюдалось.
- Постороннее: в корне репозитория есть каталоги `com/`, `org/`, `ci-artifacts*` — вне задачи, не трогал.

## Коммит

Тесты и отчёт закоммичены в `feature/ARCH-001-it4-generation` (без push/merge, ветка не переключалась).