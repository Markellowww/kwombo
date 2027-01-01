# ARCH-001 / IT-4 — отчёт tester (generation)

Ветка: `feature/ARCH-001-it4-generation`. Дата: 2027-01-02.

СТАТУС: **DONE** — повторный прогон после фиксов D1/D2 (HEAD cd8f710) зелёный, оба дефекта закрыты.
Первичный прогон (HEAD c869728) был NEEDS_FIX — детали ниже сохранены для истории.

## Повторный прогон после фиксов D1/D2 (цикл 1/3, HEAD cd8f710)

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