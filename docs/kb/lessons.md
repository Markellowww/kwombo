# Уроки (ARCH-001)

## IT-0 (2026-12-30)

Источники: `docs/tasks/ARCH-001/it0-report.md` (разделы ревью и «Фикс CI»),
`it0-test-report.md`, CI-логи (`ci-failed2.log`, `ci-integration2-full.log`).

### 1. Exec-бит gradlew при коммите с Windows
Git на Windows не ставит exec-бит → на ubuntu-runner `./gradlew` падает с Permission denied.
Фикс: `git update-index --chmod=+x gradlew` (режим в индексе 100644 → 100755),
плюс `.gitattributes` `gradlew text eol=lf`. Проверка: `git ls-files -s gradlew` → `100755`.

### 2. Testcontainers ≤ 1.21.3 несовместим с Docker Engine 29
Engine ≥ 29 требует API ≥ 1.40; testcontainers 1.21.3 при неизвестной версии API
принудительно ставит 1.32 (`DockerClientProviderStrategy.getClientForConfig`, проверено по байткоду)
→ HTTP 400 «client version 1.32 is too old» → «Could not find a valid Docker environment» за 0.004s.
Локально Windows/Docker Desktop API 1.32 принимал — потому не воспроизводилось.
**Фикс: bump до 1.21.4** (default API 1.44 + fallback 1.32), коммит `86e76ef`.
Не откатывать ниже 1.21.4. Хардкод `api.version` в билде отклонён — сломается на будущих Engine.

### 3. SLF4J NOP скрывает диагностику Testcontainers
Без binding'а Testcontainers молча глотает INFO/WARN стратегий обнаружения Docker —
в CI-логе только финальное «Could not find a valid Docker environment», без причин.
Дополнительно транзитивный `slf4j-api:1.7.36` от testcontainers побеждал каталожные 2.0.17
на test-classpath testkit. Фикс в `kwombo-testkit/build.gradle.kts`:
`testRuntimeOnly(platform(libs.slf4j.api))` (constraint до 2.0.17) + `testRuntimeOnly(libs.slf4j.simple)`.
Именно живой логгер вскрыл настоящую причину из урока №2. В CI добавлены `docker info` и `--info`.

### 4. Split DDL по `;` требует strip комментариев заранее
Строка комментария `-- ... products; order_items ...` резалась по `;`, хвост склеивался
со следующим statement → syntax error. Фикс: удаление полнострочных `--`-комментариев
ДО split по `;` (`PostgresSandboxIT.applyDdl`/`stripComments`). В `sandbox-mysql.sql`/`sandbox-oracle.sql`
комментарии тоже содержат `;` — раннерам IT-8/9 нужен тот же порядок strip-then-split
(логика пока продублирована в тесте; общий хелпер в testkit — открытая задача).

### 5. Maven Central 429 — временный сбой
По свидетельству участника конвейера (задача ARCH-001): CI падал из-за HTTP 429 от Maven Central
при скачивании зависимостей — лечится rerun failed jobs, не правками билда.
Оговорка: в сохранённых локально CI-логах (`ci-*.log`) и отчётах IT-0 этот сбой не зафиксирован —
подтверждающего артефакта в репозитории нет.

### 6. Testcontainers getJdbcUrl() — URL схемы jdbc:tc:
`PostgreSQLContainer.getJdbcUrl()` в IT-0 вернул URL `jdbc:tc:postgresql:...` (Testcontainers
JDBC-схема, требует отдельного jdbc-модуля Testcontainers на classpath — его не было),
а обычный PG-драйвер в testkit тоже не был подключён → `No suitable driver found`.
Фикс в тесте: подключение через `PGSimpleDataSource` (host/port/db контейнера)
+ `testImplementation(libs.postgresql.driver)` в testkit
(main-код testkit остаётся без драйверов — правило плана §3.2).

## IT-1 (2026-12-30, доменная модель)

Источники: `docs/tasks/ARCH-001/it1-report.md`, `it1-test-report.md`, `status.md`;
код `kwombo-model/src/main/java/.../model/`. Нумерация уроков сквозная (№1–6 — IT-0).

### 7. Map.copyOf не гарантирует порядок итерации
`SchemaModel.tables` — `Map.copyOf`: immutable, но порядок обхода не определён.
Для воспроизводимости генерации по seed (AC-18) в IT-3 (`DependencyGraph`) и IT-5
(`InsertPlanner`) нужен **детерминированный обход** (например, сортировка ключей),
а не итерация по `tables` как есть. Зафиксировано в status.md как заметка для итераций.

### 8. Инвариант непустых FK-колонок — решён в IT-2 на уровне introspector
`ForeignKeyMeta` осознанно не валидирует вырожденные входы (контракт Домен.md не расширять):
пустые `sourceColumns` → `isNullable` даёт vacuous true (`allMatch` на пустом stream);
mismatch длин source/target не проверяется; дубликаты имён колонок в `TableMeta` допустимы
(`columnByName` берёт первую). Поведение закреплено тестами `DomainModelEdgeCasesTest`.
**Итог (IT-2)**: инвариант обеспечивает `JdbcSchemaIntrospector.buildForeignKey`
(пустые/разнодлинные/null-списки → `IllegalStateException`), модель не тронута.
Ветки «пустой список / mismatch длин» через JDBC структурно недостижимы (каждая строка
getImportedKeys даёт пару source/target) — защитный код без прямого unit-покрытия, риск низкий.

### 9. IllegalArgumentException в columnByName — выбранный контракт
Домен.md не задаёт тип исключения для отсутствующей колонки. Выбран
`IllegalArgumentException` (стандартный для «аргумент не найден»), сообщение содержит
имя колонки и таблицы; закреплено тестом AC-3 и принято тестировщиком.
Смежные решения контракта: `SchemaModel.get(unknownRef)` → null (точно как в Домен.md),
но `get(null)` → NPE (следствие `Map.copyOf`, не принимает null-ключи даже на чтение);
`columnByName(null)` → NPE (`Objects.requireNonNull`).

## IT-2 (2026-12-30, introspection + SPI + PostgreSQL CHECK)

Источники: `docs/tasks/ARCH-001/it2-report.md` (включая ревью-фиксы F1–F5),
`it2-test-report.md` (повторный прогон); код `kwombo-core/.../core/{spi,introspection}/`,
`kwombo-dialect-postgres/`. Нумерация сквозная (№1–6 — IT-0, №7–9 — IT-1).

### 10. LIKE-паттерны getTables/getColumns требуют экранирования + exact post-filter
`DatabaseMetaData.getTables/getColumns` принимают LIKE-паттерны: `_` и `%` в именах схем/таблиц
матчатся как wildcard → тихая порча модели (колонки коллизионной таблицы `orderXitems` попадают
в `order_items`). Фикс F1 в `JdbcSchemaIntrospector`: `searchStringEscape(md)` — escape драйвера
через `getSearchStringEscape()` (null → `"\\"`), `escapePattern` экранирует сам escape-символ,
`_` и `%`; плюс exact post-filter по `TABLE_SCHEM`/`TABLE_NAME` — корректность даже для драйвера
без escape. `getPrimaryKeys`/`getImportedKeys`/`getIndexInfo` принимают точные имена — экранирование
им не нужно. Unit-фикстура обязана честно эмулировать LIKE-семантику, иначе баг не воспроизводится.

### 11. Multi-column CHECK нельзя атрибутировать — RHS только литералы
Фикс F2: в `CheckColumnAttribution` границы BETWEEN и элементы IN/ANY — грамматика `LITERAL_ELEMENT`
(число/строка с опциональным кастом), не `.+`. Идентификатор в RHS (`price BETWEEN min_price AND
max_price`) → паттерн не матчится → null → WARN introspector'а со списком constraint-имён.
Иначе multi-column CHECK молча ляжет на одну колонку и исказит генерацию (план §4.2).

### 12. pgjdbc: nativeTypeName для BIGSERIAL = "bigserial", не "int8"
Проверено живым probe PG16 + pgjdbc 42.7.5 (матрица AC-5, 44 колонки): BIGSERIAL → sqlType BIGINT,
`nativeTypeName="bigserial"`; TEXT → VARCHAR/`text` size 2147483647; bool → BIT size 1;
TIMESTAMP 29/6; DATE 13/0; DEFAULT рендерится как `'NEW'::character varying`.
Это поведение драйвера, не дефект. **Генераторы IT-4 должны опираться на sqlType, не на nativeTypeName.**

### 13. CHECK-префикс срезать только по границе слова
Фикс F4: `startsWith("CHECK")` обрезал колонку `checkout`. Правильно — regex
`^CHECK(?=[\s(])\s*` (case-insensitive): срезается только ключевое слово перед пробелом/скобкой.

### 14. Атрибуция имён колонок: exact-match раньше case-fallback
Фикс F5: `resolveColumn` сначала точное совпадение с оригинальными именами колонок,
lower-case fallback — только при ЕДИНСТВЕННОМ case-отличном кандидате; два кандидата
("Age" и age) → null (не угадываем). Возвращается оригинальное имя. На реальном PG
неоднозначность структурно недостижима, но контракт закреплён unit-тестами.

### 15. LITERAL_ELEMENT не покрывает скобочные/typmod-касты — ЗАКРЫТО в IT-4
Текущая грамматика каста: числа — `(?:::[a-zA-Z ]+)?` (без цифр/скобок в имени типа),
строки — `::\s*[a-zA-Z ]+`. Касты вида `::numeric(10,2)` или вложенные скобочные формы
не матчятся → простой CHECK останется неатрибутованным (безопасно, но неполно).
**Итог (IT-4)**: грамматика вынесена в `core.checks.CheckGrammar` — typmod `::numeric(10,2)`,
многословные типы, `::text[]`, скобочные `(0)::numeric(10,2)` принимаются; потребители —
атрибуция (introspection) и парсер домена (generation), одни и те же выражения из одного места.

### 16. splitTopLevelAnd сломается о MySQL BETWEEN ... AND — грамматика закрыта в IT-4, ридер IT-8
`CheckColumnAttribution.splitTopLevelAnd` защищён от AND внутри BETWEEN только проверкой
«всё выражение целиком матчит BETWEEN-паттерн». Составное выражение вида
`x BETWEEN 1 AND 5 AND y > 0` расколется по AND из BETWEEN. На PG не воспроизводится
(PG нормализует BETWEEN в `(x >= 1) AND (x <= 5)` — скобки), но MySQL отдаёт BETWEEN как есть.
**Итог (IT-4)**: `CheckGrammar.splitTopLevelAnd` корректно режет составное BETWEEN+AND одной
колонки (тест `compoundBetweenWithAndOnSameColumnIsAttributed`); поведение на живом MySQL
проверить в IT-8 (MySqlDialect/ридер).

## IT-3 (2026-12-30…2027-01-02, граф зависимостей + generation SPI)

Источники: `docs/tasks/ARCH-001/it3-report.md` (разделы «Решения» и «Исправления после ревью»),
`it3-test-report.md` (первый и повторный прогоны); код `kwombo-core/.../core/graph/`.
Нумерация сквозная (№1–6 — IT-0, №7–9 — IT-1, №10–16 — IT-2).

### 17. Итеративный разрыв циклов ОБЯЗАН фильтровать уже удалённые рёбра (BLOCKER-1)
При параллельных FK между парой таблиц цикла `cycleEdges` брал min(FK_ORDER) среди ВСЕХ
рёбер хопа — включая уже отложенное. Каждая итерация фазы 2 выбирала то же удалённое ребро →
`removed.add` возвращал false → бесконечный цикл (hang, не исключение). Фикс `c660e3f`:
`cycleEdges(cycle, removed)` / `findCycleAmong(root, removed)` выбирают кандидата только среди
ЖИВЫХ рёбер; каждая итерация гарантированно удаляет новое ребро → завершение ≤ |E| итераций.
Побочный эффект: сообщение `UnresolvableCycleException` содержит только живые constraint'ы.
Обобщение: любой итеративный алгоритм «найди цикл → удали ребро → повтори» должен искать цикл
и выбирать кандидата по одному и тому же отфильтрованному графу.

### 18. Прогресс-инвариант + fail-fast вместо while(true) без гарантий
Страховка к уроку №17: `if (!removed.add(toDefer)) throw IllegalStateException(...)` — если
инвариант «каждая итерация удаляет новое ребро» когда-нибудь нарушится, алгоритм падает с
диагностикой, а не висит. Дёшево, срабатывать не должно, но hang в библиотеке недопустим.

### 19. Тесты на потенциальные hang — только с assertTimeoutPreemptively
Обычный JUnit-тест на сценарии зацикливания вешает весь прогон (CI — до job timeout).
Все параллельно-FK цикл-тесты обёрнуты в `assertTimeoutPreemptively(10s)`
(concurrency-тесты — invokeAll с таймаутом 20s, без Thread.sleep). Урок из ревью: старый тест
`parallelNullableFkDoesNotDissolveRequiredCycle` был зелёным на багованном коде, потому что
min-кандидатом случайно был NOT NULL — исключение вылетало ДО проблемного пути. Регрессионный
тест должен реально гонять проблемный путь (nullable-рёбро сделано min по FK_ORDER).

### 20. Однопроходный defer-on-the-fly ломает mixed-циклы — разрыв отдельной фазой
Наивный DFS с отсрочкой ребра в момент обнаружения цикла некорректен: nullable-ребро цикла
может быть уже пройдено по стеку, когда цикл замыкается через NOT NULL ребро (фикстура
`mixedCycle`: отсрочить надо a→b, но post-order уже поставил бы b раньше a, нарушив NOT NULL b→a).
Правильно: фаза 1 (self-ref/skip/out-of-schema) → фаза 2 (итеративный поиск цикла → выбор ребра →
удаление → повтор до ацикличности) → фаза 3 (post-order DFS + досев отрезанных участников —
они нужны для deferred UPDATE; корни поиска включают target'ы отложенных рёбер).

### 21. «target последний» несовместимо с циклом через ребро самого target
Гарантия «target last» (AC-9) действует только для ациклического случая. Если цикл разрывается
через ребро target'а, порядок `[target, второй участник]`: deferred UPDATE ссылается на строки
второго участника — они обязаны быть в order. В mixed-cycle наоборот NOT NULL b→a требует a
раньше b. «target всегда последний» для циклов физически невозможно без нарушения NOT NULL FK —
задокументировано в javadoc `resolveInsertOrder`/`InsertOrderResult` (MINOR-2).

### 22. FK на таблицу вне схемы: NOT NULL fail-fast / nullable удаление без deferred
NOT NULL FK → `IllegalStateException` с constraint-именем и schema.table отсутствующего родителя
(обязательные данные родителя сгенерировать невозможно). Nullable FK → ребро молча удаляется,
родитель не попадает в order и НЕ становится deferred (обновлять нечего — строки родителя не
будет), независимо от skipNullableForeignKeys. skip=true НЕ маскирует NOT NULL out-of-schema FK.
Открыто для IT-6: warnings о пропущенных nullable out-of-schema FK в `ExecutionResult`.

## IT-4 (2027-01-02, генерация значений + core.checks)

Источники: `docs/tasks/ARCH-001/it4-report.md` (фикс clamp-семантики, циклы 1/3 и 2/3),
`it4-test-report.md` (первичный прогон NEEDS_FIX D1/D2 + оба повторных); код
`kwombo-core/.../core/{generation,checks}/`. Нумерация сквозная (№1–6 — IT-0, №7–9 — IT-1,
№10–16 — IT-2, №17–22 — IT-3).

### 23. BigDecimal.equals scale-sensitive — UNIQUE и пересечения требуют нормализации
SQL UNIQUE на NUMERIC сравнивает числа ЧИСЛЕННО, а `BigDecimal.equals` различает scale
(1.0 ≠ 1.00 ≠ 1E+0) — без нормализации трекер пропускал бы дубли, которые БД отвергнет.
Фикс MAJOR-1: `UniquenessTracker.normalize()` — `stripTrailingZeros()` на И lookup, И register
(односторонняя нормализация ломает сравнение), включая члены составных комбинаций;
копия null-tolerant (`Collections.unmodifiableList(new ArrayList<>(...))`, не `List.copyOf` —
nullable член составного UNIQUE даёт null). Сравнения границ — `compareTo`.
**Остаток (IT-5, MINOR-A)**: `retainAll` в InList∩InList (`GeneratorRegistry.java:186`,
`SimpleCheckParser.java:127`) всё ещё equals-based — канонизировать перед пересечением.

### 24. Тернарник double:float продвигается к double (JLS 15.25) — упаковка Float недостижима
`cond ? decimal.doubleValue() : decimal.floatValue()` — numeric conditional expression:
бинарное числовое продвижение приводит ВСЮ операцию к double, javac вставляет `f2d` на
float-ветке (подтверждено javap), результат всегда `Double`. Ветка `.floatValue()` семантически
недостижима как Float → FLOAT/REAL-колонки получали Double (ложная точность + ClassCastException
у потребителя export). Фикс D2: if/else с раздельными return (или явная упаковка веток в Object).
Обобщение: тернарник с разными примитивными числовыми типами веток — не «выбор типа», а продвижение.

### 25. Clamp дефолтного диапазона не должен пересекаться с CHECK до пересечения с типом
Дефолтный домен [-10000, 10000] — предпочтение, не граница. Баг: SMALLINT + `s >= 32760` —
пересечение дефолта с CHECK пусто → ложный ISE, хотя CHECK ∩ type-bounds = [32760, 32767] валидно.
Правильный порядок: (1) CHECK ∩ границы ТИПА — жёстко, пусто → IllegalStateException fail-fast;
(2) дефолтный домен пересекается дополнительно, ТОЛЬКО если результат непуст; иначе генерация
в CHECK ∩ type-bounds. Единая семантика для integral и decimal (decimal — unscaled BigInteger).
Побочно: односторонний decimal CHECK вне дефолта вырождается в точку на границе CHECK —
валидно, но для UNIQUE исчерпаемо (предупреждение планировщика — IT-5); span BIGINT без CHECK
считать через BigInteger (long-переполнение).

### 26. Распознанный CHECK нельзя молча игнорировать — WARN+fallback либо семантика
Числовой CHECK на TIMESTAMP/TIME единице-неоднозначен (дни? миллисекунды?). Молчаливый сброс
сужения нарушил бы принцип AC-16. Принято (MAJOR-2): WARN один раз на колонку (кэш по ColumnMeta)
+ генерация по типу; DATE сохраняет epoch-days трактовку. Смежное решение MINOR-3: merge
Range+InList — пересечение (compareTo), а не сброс ОБОИХ распознанных CHECK; пустое пересечение
распознанных constraint'ов → ISE с диагностикой (в т.ч. строковый IN vs числовой Range —
fail-fast приемлемее тихой генерации мусора, вердикт tester'а цикла 2). «нераспознанное →
fallback + WARN» относится только к НЕраспознанным паттернам (parse → null).

### 27. '::' искать вне кавычек — посимвольное сканирование с toggle
`indexOf("::")` резал строковый литерал `'a::b'` как каст. Фикс MINOR-5:
`indexOfCastOutsideQuotes` сканирует посимвольно, toggle по `'`; SQL-escape `''` переключает
дважды — остаётся внутри литерала (`'a''::''b'` → значение `a'::'b`). Настоящий каст ПОСЛЕ
литерала по-прежнему снимается. Любая лексическая операция над SQL-выражением обязана
учитывать строковые литералы (то же — запятые в IN-списках, AND внутри BETWEEN).

### 28. Boolean-домен — проверять ОБЕ границы для КАЖДОГО значения
Баг D1: `canBeTrue` смотрел только на max, `canBeFalse` только на min → BOOLEAN + CHECK [2,3]
молча генерировал случайный boolean. Правильно: значение v допустимо, только если
`(min == null || min <= v) && (max == null || max >= v)`; оба значения недопустимы → ISE
«excludes both boolean values» (в т.ч. полностью отрицательный диапазон [-5,-1] — не «только false»).
IN-ветка аналогично (MINOR-6): truthy() удалён, домен фильтруется по допустимости
(0 → только false, 1 → только true, IN (0,1) → оба, IN (2,3) → ISE). Обобщение: сужение
дискретного домена — фильтр по принадлежности КАЖДОГО элемента, не односторонние сравнения.