# ARCH-001 / IT-2 — отчёт тестировщика (introspection + dialect SPI + PostgreSQL CHECK)

Ветка: `feature/ARCH-001-it2-introspection` (базовый коммит разработчика `7cb5aab`).
Дата: 2026-12-30. Windows / cmd.exe, Java 17, Gradle 8.14.3 (wrapper), Docker Desktop доступен.

## СТАТУС: DONE

Дефектов реализации не найдено. Пробелы покрытия закрыты тестами (только `src/test/`).

## Матрица AC → тесты (проверено по существу, не по it2-report.md)

### AC-5 — все таблицы/колонки/типы/size/scale/nullable/autoIncrement/default
**PASS.** Проверка разработчика `ac5AllTablesAndColumnsRecognized` была ВЫБОРОЧНОЙ:
из 44 колонок песочницы полные assert'ы покрывали ~20; не проверялись, например,
`orders.customer_id/product_id`, `employees.full_name`, `cycle_*.name`, `profiles.user_id/tenant_id`,
`nativeTypeName` почти нигде, часть DEFAULT — только на наличие.
- **Добавлен** `PostgresIntrospectionIT.ac5EveryColumnMatchesFullExpectedMatrix`:
  полная матрица всех **44 колонок × 11 таблиц** — sqlType / nativeTypeName / size / scale /
  nullable / autoIncrement / default (точный текст или `null`) по каждой + PK каждой таблицы.
  Ожидаемые значения сверены живым probe-контейнером PG16 + pgjdbc 42.7.5 (временный тест,
  удалён после снятия фактов). Факты: BIGSERIAL → `nativeTypeName="bigserial"` (НЕ `int8`),
  TEXT → VARCHAR/`text` size 2147483647, bool → BIT size 1, TIMESTAMP 29/6, DATE 13/0,
  DEFAULT `'NEW'::character varying`, `0.00`, `true`, `CURRENT_TIMESTAMP`, `1`, `0`.
  Это поведение драйвера, не дефект интроспектора.
- Unit-дополнения (`JdbcSchemaIntrospectorTest`): флаги nullable/autoIncrement/default по
  значениям драйвера, неизвестный JDBC-код → OTHER, сортировка колонок по имени,
  таблица без PK → пустой список, VIEW не попадает в tables.

### AC-6 — составной FK / self-ref / зеркальные incomingFks
**PASS.** `ac6CompositeForeignKeyIsSingleMetaWithOrderedColumns`: ровно ОДИН
`fk_order_items_order_product`, sourceColumns `[order_id, product_id]` (KEY_SEQ),
targetColumns `[id, product_id]`; одинарный FK на products отдельный (всего 2).
`ac6SelfReferenceAndMirroredIncomingFks`: self-ref employees есть, зеркалится; все 10 FK
проверены и по количеству (10==10), и по содержимому (тот же instance в incomingFks цели).
- **Добавлено**: unit — KEY_SEQ-порядок при перемешанных строках драйвера, группировка
  null FK_NAME (синтетическое имя `fk_<src>_<tgt>_<col>`, план R8), два безымянных FK на
  РАЗНЫЕ цели не сливаются, null PKTABLE_SCHEM → схема источника;
  IT (`PostgresIntrospectionEdgeCasesIT`) — два именованных FK на ОДНУ целевую таблицу
  (message.sender_id/recipient_id → person): 2 отдельных ForeignKeyMeta, оба зеркальны
  в person.incomingFks (количество и содержимое).
- Ограничение (задокументировано разработчиком, не дефект): два FK с null-именем на одну
  цель сольются — драйверы PG/MySQL/Oracle имена дают.

### AC-7 — CHECK атрибутированы только нужным колонкам, NOT NULL не попал
**PASS.** `ac7ChecksAttributedToColumnsAndNoNotNullChecks`: chk_customers_age → age,
chk_orders_status → status (PG-форма `= ANY (ARRAY[...])`), BETWEEN → quantity/score/price;
ровно 5 CHECK, ни одного IS NOT NULL.
- **Добавлено IT**: `complexCheckIsNotAttributedAndSimpleOnesLandOnlyOnTheirColumns` —
  на живом PG сложные (`age >= 18 AND score > 0`) и OR чеки НЕ атрибутированы ни одной
  колонке (WARN со списком имён подтверждён в XML-отчёте: `[chk_guarded_complex,
  chk_guarded_or]`), простые — только своим колонкам, NOT NULL PK не в checks;
  `checkReaderDoesNotLeakSameNamedTableFromAnotherSchema` — одноимённая таблица
  `customers` в двух схемах: каждая introspection видит ТОЛЬКО свой CHECK
  (фикс §4.2 — фильтр pg_namespace — работает в обе стороны).

### AC-8 — GenericDialect/NoOp fallback: WARN + пустой список, без падения
**PASS.** Unit: `GenericDialectTest.noOpReaderReturnsEmptyListWithoutThrowing`,
`DialectRegistryTest.unsupportedDatabaseFallsBackToGenericDialect` (+ first-supporting-wins,
пустой ServiceLoader в core). IT: `ac8GenericDialectProducesEmptyChecksOnRealDatabase` —
пустой registry на живом PG: все checks пусты, остальная introspection работает.
WARN проверен фактически по system-err XML-отчётов: `DialectRegistry — No dialect
registered ... falling back to GenericDialect` и `NoOpCheckConstraintReader — No CHECK
constraint reader ...` (и в unit, и в integration прогонах).

## Инвариант FK (introspector, lesson №8)

Валидация в `JdbcSchemaIntrospector.buildForeignKey` есть (пустые списки, mismatch длин,
null-элементы → IllegalStateException). Достижимые через JDBC ветки покрыты новыми unit:
`fkWithNullSourceColumnIsRejected`, `fkWithNullTargetColumnIsRejected` (JDK-прокси
DatabaseMetaData, без mock-библиотек). Ветки «пустой список / разные длины» через
`getImportedKeys` структурно недостижимы (каждая строка даёт ровно пару source/target) —
остаются защитой инварианта; прямого unit на них без рефлексии в package-private метод
не сделать, зафиксировано как остаточный риск (низкий).

## Добавленные тесты

| Файл | Тестов | Что закрывает |
|---|---|---|
| `kwombo-core/src/test/java/.../core/introspection/JdbcSchemaIntrospectorTest.java` (новый) | 18 | инвариант FK (null-колонки), null FK_NAME + синтетическое имя (R8), KEY_SEQ при перемешанных строках, PK-порядок, VIEW исключён, таблица без PK/FK, unknown type → OTHER, флаги колонок, сортировка, UNIQUE (PK-индекс исключён, statistic-строки, составной PK vs subset), null schemaName → getSchema, нерезолвимая схема → NPE, null-аргументы, 4 параллельные introspection → равные модели |
| `kwombo-dialect-postgres/src/test/java/.../PostgresIntrospectionEdgeCasesIT.java` (новый) | 7 | таблица без PK/FK + DEFAULT now(), VIEW не в tables, 2 FK на одну цель + зеркальность, составной UNIQUE ≠ PK + не-unique индекс игнорируется, сложные/OR CHECK не атрибутированы (WARN), изоляция схем CHECK-ридера, 4 параллельные introspection одной схемы на разных соединениях |
| `PostgresIntrospectionIT.java` (+1 тест) | +1 | AC-5: полная матрица 44 колонок |

Без Thread.sleep, без зависимости от порядка: каждый IT — своя свежая случайная схема;
параллельность — ExecutorService.invokeAll с таймаутом, сравнение по equals records.

## ПРОВЕРЕНО (фактические прогоны, числа из XML `*/build/test-results/{test,integrationTest}/TEST-*.xml`)

| Команда | Результат |
|---|---|
| `gradlew.bat build --no-daemon --rerun-tasks` (до правок, без Docker) | BUILD SUCCESSFUL, **81 unit, 0 failures** — подтверждает it2-report.md |
| `gradlew.bat integrationTest --no-daemon` (до правок) | UP-TO-DATE (кэш разработчика); перезапущено с `--rerun-tasks` — 16 прежних IT прошли (6 PostgresIntrospectionIT + 10 PostgresSandboxIT); единственный FAILED — мой новый матричный тест с ожиданием `int8` вместо фактического `bigserial` (ошибка ожидания теста, исправлено по факту живого probe, не дефект кода) |
| `gradlew.bat build --no-daemon --rerun-tasks` (после) | BUILD SUCCESSFUL, **99 unit, 0 failures, 0 errors, 0 skipped** |
| `gradlew.bat integrationTest --no-daemon --rerun-tasks` (после) | BUILD SUCCESSFUL, **24 integration, 0 failures** (PostgresIntrospectionIT 7 + EdgeCasesIT 7 + PostgresSandboxIT 10) |
| `gradlew.bat build integrationTest --no-daemon --rerun-tasks` (финальный, единый) | BUILD SUCCESSFUL in 2m 45s, 54 tasks executed; **99 + 24 = 123 теста, 0 failures/errors/skipped** |

Число тестов: unit **81 → 99** (+18), integration **16 → 24** (+8). Итого 97 → 123.

WARN-логи AC-7/AC-8 подтверждены чтением system-err в XML-отчётах (см. выше).

## РИСКИ И ВОПРОСЫ

1. **nativeTypeName BIGSERIAL = "bigserial"** (pgjdbc 42.7.5): генераторы IT-4 должны
   опираться на sqlType BIGINT, а не на nativeTypeName — зафиксировано матрицей AC-5.
2. Ветки валидации FK «пустой список / mismatch длин» недостижимы через публичный API —
   защитный код без прямого покрытия (низкий риск, см. выше).
3. AC-8 проверен на «неподдержанной» СУБД через пустой registry на живом PG (реальной
   третьей СУБД в тестах нет — H2/иные не подключены к проекту; поведение fallback при
   этом эквивалентно). Полноценная проверка на другой СУБД придёт с IT-8 (MySQL).
4. Посторонние наблюдения (не правил, вне роли tester): артефакты отладки IT-0 в корне
   репозитория (`ci-*.log`, `dj-*.jar`, `deps*.txt` и т.п.) — кандидаты на уборку/.gitignore;
   `applyDdl`/strip-then-split дублируется в трёх IT-классах (открытая задача testkit).
5. `@WebMvcTest`/`@DataJpaTest` неприменимы: проект — не Spring-приложение (план §3.2,
   web-модуль будущий); БД-уровень покрыт Testcontainers согласно плану §8.

---

## Повторный прогон после ревью-фиксов (цикл 1/3)

Дата: 2026-12-30. Ветка `feature/ARCH-001-it2-introspection`, базовый коммит фиксов `edf057c`,
коммит тестировщика `b1601f8`. Windows / cmd.exe, Docker Desktop 29.8.2 доступен.

### СТАТУС: DONE

Дефектов в фиксах F1–F5 не найдено; пробелы покрытия закрыты 9 новыми тестами (только `src/test/`).

### Вердикт по каждому фиксу (проверено чтением кода + прогоном тестов, не по it2-report.md)

| Фикс | Вердикт | Доказательство |
|---|---|---|
| **F1** escapePattern + exact post-filter | **ПОДТВЕРЖДЁН** | Код: `escapePattern` экранирует escape-символ, `_`, `%` (JdbcSchemaIntrospector); exact post-filter по TABLE_SCHEM/TABLE_NAME в `readTables`/`readColumnRows`. Unit-фикстура честно эмулирует LIKE (`likeMatches` с escape-семантикой): коллизии `_` в таблице/схеме + драйвер без escape → post-filter. **Пробел закрыт**: `%` и сам escape-символ в именах кодом поддержаны, но тестов не было → добавлены 3 unit + 1 IT (см. ниже). |
| **F2** литерал-only RHS в BETWEEN/IN/ANY | **ПОДТВЕРЖДЁН** | Код: грамматика `LITERAL_ELEMENT` (числа с опц. знаком/дробью/кастом, строки с опц. кастом); идентификатор → паттерн не матчится → null → WARN. Unit-негативные: BETWEEN с идентификаторами (обе и смешанная границы), IN/ANY с идентификаторами, смешанные списки. IT `multiColumnBetweenAndInChecksAreNotAttributedAndWarnIsLogged` — на живом PG все checks пусты, WARN с обоими constraint-именами (тест сам перехватывает System.err). **AC-7 не сломан**: IT `ac7ChecksAttributedToColumnsAndNoNotNullChecks` — ровно 5 чеков песочницы (age>=18, status IN→ANY-ARRAY с кастами, BETWEEN quantity/score/price) атрибутированы. Пробел закрыт: отрицательные/дробные литералы и пустая строка (+2 unit). |
| **F3** однократное чтение колонок | **ПОДТВЕРЖДЁН** | Код: `readColumnRows` один раз, имена передаются в `readChecks` — второго `getColumns` нет. Unit-счётчик `getColumnsCalls == 1` на таблицу + CHECK из тех же строк. Пробел закрыт: счётчик на 3 таблицах → ровно 3 вызова (+1 unit). |
| **F4** граница слова CHECK | **ПОДТВЕРЖДЁН** | Код: regex `^CHECK(?=[\s(])\s*` (case-insensitive). Unit `checkPrefixIsStrippedOnlyAtWordBoundary` (`checkout >= 0`, `CHECK (checkout >= 0)`, `CHECK(checkout >= 0)`, lowercase). Пробел закрыт: +1 IT на живом PG — `chk_payments_checkout` реально атрибутирован колонке checkout. |
| **F5** exact-match сначала | **ПОДТВЕРЖДЁН** | Код: `resolveColumn` — exact, затем lower-case fallback только при единственном кандидате; два case-кандидата → null. Unit: exact-wins, ambiguous ("Age"+age, `AGE >= 18`) → null, single fallback → оригинальное имя. Пробел закрыт: +1 IT — таблица с `"Age"` и `age`, каждый CHECK ложится на свою exact-колонку. Замечание: неоднозначный кандидат на реальном PG структурно недостижим (выражение ссылается на существующую колонку с точным регистром) — unit-покрытия для null-ветки достаточно. |

### Добавленные тесты (коммит `b1601f8`, только src/test/)

| Файл | Тестов | Что закрывает |
|---|---|---|
| `kwombo-core/.../introspection/JdbcSchemaIntrospectorTest.java` | +4 | F1: `%` в имени таблицы (`rate%limit` vs `rateXlimit`), `%` в имени схемы (`app%schema` vs `appXschema`), escape-символ `\` в имени (`a\b` vs `ab` — без экранирования самого escape паттерн `a\b` матчился бы с "ab"); F3: ровно 1 вызов getColumns НА КАЖДУЮ из 3 таблиц |
| `kwombo-core/.../introspection/CheckColumnAttributionTest.java` | +2 | F2: отрицательные/дробные литералы (в т.ч. `(-0.5)::numeric`), пустая строка `''` в сравнении и IN — по-прежнему атрибутируются |
| `kwombo-dialect-postgres/.../PostgresIntrospectionEdgeCasesIT.java` | +3 | F1 на живом PG: quoted-таблицы `"rate%limit"`/`"a\b"` не смешивают колонки с коллизионными; F4 на живом PG: `CHECK (checkout >= 0)` → checkout; F5 на живом PG: `"Age"`+`age` — каждый CHECK на своей exact-колонке |

Без Thread.sleep, без зависимости от порядка; каждый IT — своя свежая случайная схема.

### Регрессия AC-5…AC-8 — всё PASS

- **AC-5**: `ac5EveryColumnMatchesFullExpectedMatrix` — полная матрица 44 колонок × 11 таблиц
  (sqlType/nativeTypeName/size/scale/nullable/autoIncrement/default + PK каждой таблицы) зелёная.
- **AC-6**: составной FK `fk_order_items_order_product` — ОДИН ForeignKeyMeta,
  sourceColumns [order_id, product_id]; self-ref employees; 10==10 зеркальных FK (по instance);
  2 именованных FK на одну цель не сливаются (EdgeCasesIT).
- **AC-7**: ровно 5 CHECK песочницы атрибутированы нужным колонкам, ни одного IS NOT NULL;
  сложные/OR — не атрибутированы, WARN `[chk_guarded_complex, chk_guarded_or]` подтверждён
  в system-err XML; изоляция схем CHECK-ридера работает в обе стороны.
- **AC-8**: пустой registry на живом PG — все checks пусты, introspection работает;
  WARN `DialectRegistry — falling back to GenericDialect` + `NoOpCheckConstraintReader`
  подтверждены в system-err XML финального прогона.

### ПРОВЕРЕНО (фактические прогоны, числа из XML `*/build/test-results/{test,integrationTest}/TEST-*.xml`)

| Команда | Результат |
|---|---|
| `gradlew.bat build integrationTest --no-daemon --rerun-tasks` (на `edf057c`, до моих добавлений) | BUILD SUCCESSFUL in 47s, 54 tasks executed; **111 unit + 26 integration = 137, 0 failures/errors/skipped** — заявленные числа it2-report.md подтверждены |
| `gradlew.bat build integrationTest --no-daemon --rerun-tasks` (финальный, на `b1601f8`) | BUILD SUCCESSFUL in 47s, 54 tasks executed; **117 unit + 29 integration = 146 тестов, 0 failures/errors/skipped** |

Разбивка финального прогона: model 41, core 50 (CheckColumnAttributionTest 16 +
JdbcSchemaIntrospectorTest 26 + DialectRegistryTest 3 + GenericDialectTest 4 + smoke 1),
dialect-postgres 6, testkit 15, smoke cli/mysql/oracle/flyway/liquibase 5 → unit 117;
PostgresIntrospectionIT 7 + PostgresIntrospectionEdgeCasesIT 12 + PostgresSandboxIT 10 → integration 29.

### Инцидент во время работы (постороннее, не дефект кода)

В процессе работы внешний процесс выполнил `git reset` + `git checkout main`
(reflog: `checkout: moving from feature/ARCH-001-it2-introspection to main`), из-за чего
незакоммиченные правки тестов были стёрты переключением ветки. Ветки не переключались мной
до этого момента; я вернул предписанную ветку `feature/ARCH-001-it2-introspection`
(единственное переключение — восстановление требуемого заданием состояния), заново применил
правки, закоммитил `b1601f8` и повторил полный прогон на закоммиченном состоянии.
Ничего не потеряно: финальные числа сняты после восстановления. Рекомендация оркестратору:
агенты, меняющие файлы/собирающие проект, должны работать строго по одному (правило QWEN.md).

### РИСКИ И ВОПРОСЫ (актуализация)

1. Прежние риски из первого прогона остаются (nativeTypeName bigserial для IT-4;
   защитные ветки FK без прямого покрытия; AC-8 через пустой registry, не третью СУБД).
2. Новых рисков не выявлено. F5-неоднозначность на реальном PG недостижима — риск теоретический.
3. Постороннее: артефакты отладки в корне репозитория и дублирование applyDdl — без изменений,
   вне роли tester.