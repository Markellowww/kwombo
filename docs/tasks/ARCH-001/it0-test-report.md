# ARCH-001 IT-0 — Отчёт тестировщика

Дата: 2026-12-30. Ветка: `feature/ARCH-001-it0-skeleton` (базовый коммит ba455a1; без push/merge).
СТАТУС: **DONE** — AC-1 подтверждён, AC-2 подтверждён реальным прогоном на Testcontainers PostgreSQL.

## Матрица покрытия AC (IT-0)

| AC | Тест(ы) | Уровень | Результат |
|---|---|---|---|
| AC-1: чистый checkout → `gradlew build` → все модули собираются, unit зелёные | все `*SmokeTest` (8 модулей) + `SandboxScriptsTest` (15) | unit, JUnit 5 | PASS |
| AC-2: DDL `sandbox-postgres.sql` накатывается на Testcontainers PG без ошибок | `PostgresSandboxIT.sandboxDdlAppliesWithoutErrorsAndCreatesAllTables` | integration, Testcontainers `postgres:16-alpine` | PASS |
| §6: составной FK (порядок колонок + поведение) | `compositeForeignKeyHasBothColumnsInOrder`, `compositeForeignKeyRejectsMismatchedParentRow` | integration | PASS |
| §6: self-ref employees nullable | `employeesSelfReferenceIsNullable` (metadata + NULL ok / dangling FK rejected) | integration | PASS |
| §6: циклы nullable / non-nullable + DEFERRABLE | `cyclePairsHaveExpectedNullabilityAndDeferrability`, `requiredCycleIsInsertableOnlyInsideDeferredTransaction` | integration | PASS |
| §6: UNIQUE одиночный + составной (дубликаты) | `uniqueConstraintsRejectDuplicates` | integration | PASS |
| §6: CHECK `age>=18` / `IN` / `BETWEEN` (границы 17/18, 0/1/100/101) | `checkConstraintsRejectInvalidValues` | integration | PASS |
| §6: автоинкременты + DEFAULT | `autoIncrementPksGenerateDistinctIds`, `defaultColumnsAreAppliedOnInsert` | integration | PASS |
| §6: статическое покрытие DDL всех 3 диалектов | `SandboxScriptsTest` (таблицы, constraints, identity-стратегии, DEFERRABLE) | unit, параметризованные | PASS |
| Негатив: `SandboxScripts.load` — unknown / null / empty id | `unknownDatabaseIdFails`, `nullDatabaseIdFails`, `emptyDatabaseIdFails` | unit | PASS |

## ПРОВЕРЕНО (команды и фактические результаты)

1. `gradlew.bat build --no-daemon` → **BUILD SUCCESSFUL in 8s** (45 tasks, все UP-TO-DATE — тесты не перезапускались, поэтому дополнительно:)
2. `gradlew.bat build --no-daemon --rerun-tasks` → **BUILD SUCCESSFUL in 25s, 45 actionable tasks: 45 executed** — независимый прогон: все 9 модулей собрались, все unit-тесты реально исполнились и зелёные. **AC-1 = PASS.**
3. `docker info` → Server Version 29.8.2, Docker Desktop / WSL2, OSType linux — **Docker доступен** (в отличие от прогона developer'а).
4. `gradlew.bat :kwombo-testkit:integrationTest --no-daemon` (первый прогон, до правок) → **BUILD FAILED**: `java.sql.SQLException: No suitable driver found for jdbc:postgresql://localhost:61519/test?loggerLevel=OFF` — дефект теста (см. ниже).
5. После правок: `gradlew.bat :kwombo-testkit:test :kwombo-testkit:integrationTest --no-daemon` → **BUILD SUCCESSFUL in 16s**.
6. Финальный полный прогон: `gradlew.bat build integrationTest --no-daemon --rerun-tasks` → **BUILD SUCCESSFUL in 37s, 54 actionable tasks: 54 executed**.

Сводка по JUnit XML (все модули, финальный прогон):

| Suite | tests | failures | errors |
|---|---|---|---|
| 8 × `*SmokeTest` (model, core, 3 диалекта, 2 адаптера, cli) | 8 | 0 | 0 |
| `SandboxScriptsTest` (unit) | 15 | 0 | 0 |
| `PostgresSandboxIT` (integration) | 10 | 0 | 0 |
| **Итого** | **33** | **0** | **0** |

**AC-2 = PASS** — DDL накатился на живой PostgreSQL 16 (Testcontainers), все 11 таблиц созданы,
constraints реально enforced (проверено нарушениями и граничными значениями, не только текстом скрипта).

## Найденные дефекты и исправления (только тестовая инфраструктура)

Все дефекты — в тестовом коде/конфиге IT-0, не в бизнес-логике (её ещё нет). Исправлены и закоммичены в ту же ветку:

1. **`PostgresSandboxIT` не мог подключиться к БД** (`No suitable driver found for jdbc:postgresql://...`).
   Причина: `PostgreSQLContainer.getJdbcUrl()` возвращает URL вида `jdbc:tc:postgresql:...` (Testcontainers
   JDBC-схема), а драйвера `testcontainers-jdbc` на classpath нет; при этом обычный PG-драйвер в testkit
   тоже не был подключён. Ошибка masked тем, что developer не смог прогнать тест без Docker.
   Исправлено: подключение через `PGSimpleDataSource` (host/port/db контейнера) +
   `testImplementation(libs.postgresql.driver)` в `kwombo-testkit/build.gradle.kts`
   (main-код testkit остаётся без драйверов — правило §3.2 соблюдено).
2. **Наивный split DDL по `;` ломался о `;` внутри комментариев** (`syntax error at or near "order_items"`):
   строка комментария `-- ... products; order_items ...` резалась по `;`, хвост склеивался со следующим
   statement. Исправлено: удаление полнoстрочных `--`-комментариев ДО split по `;`
   (`PostgresSandboxIT.applyDdl`/`stripComments`).
3. **Расширено покрытие** (пробелы IT-0): исходный `PostgresSandboxIT` проверял только «DDL не упал +
   count >= 11», исходный `SandboxScriptsTest` — только contains имён таблиц. Добавлено:
   - `PostgresSandboxIT`: 10 тестов — метаданные составного FK (KEY_SEQ, порядок колонок), self-ref
     nullability, циклы (nullability + `pg_constraint.condeferrable`), поведение UNIQUE/CHECK/FK
     (дубликаты, границы, «пара не существует» для составного FK), автоинкременты, DEFAULT,
     deferred-транзакция для required-цикла. Каждый тест накатывает DDL в **собственную свежую схему**
     (random name + search_path) — независимость от порядка, без общего состояния.
   - `SandboxScriptsTest`: 15 тестов — параметризованные по 3 диалектам проверки всех таблиц §6,
     составного FK, self-ref, UNIQUE/CHECK-паттернов, диалектных identity-стратегий, DEFERRABLE
     (PG/Oracle — есть, MySQL — нет), негативные null/empty/unknown id.

Без `Thread.sleep`, без зависимости от порядка тестов; ожидания — через assert на поведение/метаданные.

## Проверка качества инфраструктуры

- Теги: `test` исключает `integration`/`oracle` (корневой `build.gradle.kts`) — подтверждено:
  `build --rerun-tasks` прошёл без единого контейнерного теста; `PostgresSandboxIT` (@Tag("integration"))
  исполняется только в `integrationTest`. `oracleTest` — только с `-PoracleTests` (не запускался, по плану §8).
- DDL-файлы: все три (`sandbox-postgres/mysql/oracle.sql`) существуют и статически покрывают §6
  (проверено `SandboxScriptsTest`); postgres — проверен исполнением.
- CI (`.github/workflows/build.yml`): unit-job без Docker + отдельный integration-job — конфигурация
  согласована с тегами; фактический прогон CI не выполнялся (локальная проверка).
- Smoke-тесты модулей осмысленны для IT-0 (проверяют wiring classpath: драйверы test-only, picocli,
  datafaker, records на toolchain 17). Содержательные тесты — IT-1+ по плану.

## РИСКИ И ВОПРОСЫ (посторонние наблюдения, не блокеры IT-0)

1. DDL MySQL/Oracle не проверялись на живых СУБД (по плану — IT-8/IT-9); статические проверки не
   гарантируют диалектную исполнимость. В `sandbox-mysql.sql`/`sandbox-oracle.sql` комментарии тоже
   содержат `;` — будущим раннерам DDL (IT-8/9) нужен тот же порядок strip-then-split, либо общий
   хелпер в testkit (сейчас логика продублирована в тесте; вынесение в main testkit — за рамками IT-0 tester'а).
2. `SandboxScripts.load(null)` формирует ресурс `/sandbox-null.sql` → `IllegalArgumentException`
   (не NPE) — приемлемо, зафиксировано тестом; явной валидации аргумента в main-коде нет (не правил).
3. В `kwombo-testkit` на test-classpath нет slf4j-binding → при интеграционном прогоне SLF4J печатает
   NOP-warning (видно в XML system-err). Косметика; можно добавить `testRuntimeOnly(libs.slf4j.simple)`
   в IT-2, когда появятся логируемые классы.
4. Локальный Gradle запускался на JDK 21 (JAVA_HOME), компиляция и тесты — toolchain Java 17 (как у developer'а).
5. Параллельные запросы к генератору не тестируются — генератора ещё нет (IT-4+); для IT-0 неприменимо.

---

## Повторный прогон после ревью-фиксов (цикл 1/3)

Дата: 2026-12-30. Коммит: `8a9f4e1` («fix(ARCH-001): IT-0 review fixes — gradlew exec bit, .gitattributes,
CI permissions»), ветка `feature/ARCH-001-it0-skeleton` (без переключения, без push/merge).
СТАТУС повторной проверки: **DONE** — инфраструктурные правки ничего не сломали, AC-1 и AC-2 подтверждены повторно.

### Проверено (команды и фактические результаты)

1. `gradlew.bat clean build integrationTest --no-daemon` → **BUILD SUCCESSFUL in 41s,
   62 actionable tasks: 62 executed**. Чистый прогон с нуля (`clean`): все 9 модулей собрались,
   unit и Testcontainers-интеграция реально исполнились (не UP-TO-DATE). Docker Desktop доступен:
   `docker info` → Server Version 29.8.2, OSType linux (WSL2).
2. Сводка по JUnit XML (все модули, после `clean` — результаты только этого прогона):

   | Suite | tests | failures | errors | skipped |
   |---|---|---|---|---|
   | 8 × `*SmokeTest` (model, core, 3 диалекта, 2 адаптера, cli) | 8 | 0 | 0 | 0 |
   | `SandboxScriptsTest` (unit, testkit) | 15 | 0 | 0 | 0 |
   | `PostgresSandboxIT` (integration, Testcontainers PG 16) | 10 | 0 | 0 | 0 |
   | **Итого** | **33** | **0** | **0** | **0** |

3. `git ls-files -s gradlew` → `100755 23d15a9367071145e9c79bb4ddf879d1fbe78b5d 0 gradlew` —
   **exec-бит установлен** (фикс ревью подтверждён; на Linux-runner'ах CI `./gradlew` запустится).
4. `.gitattributes` — синтаксис корректен: `gradlew text eol=lf` (LF сохраняется в рабочей копии
   и в checkout на любом ОС), `*.bat text eol=crlf`, `*.sql text eol=lf`,
   `gradle/wrapper/gradle-wrapper.jar binary` (jar не нормализуется). Согласовано с exec-битом.
5. `.github/workflows/build.yml` — YAML синтаксически корректен (просмотр вручную):
   добавлен `permissions: contents: read` (least privilege, фикс ревью); jobs `unit` (без Docker,
   `./gradlew build`) и `integration` (`needs: unit`, `./gradlew integrationTest`) согласованы
   с тегами Gradle; upload-artifact с `if: always()`. Фактический прогон CI не выполнялся (локальная проверка).
6. Корневой `build.gradle.kts` — root java-плагин убран: `java-library` применяется только в
   `subprojects {}`, в корне лишь `shadow apply false` + общие настройки. Сборка всех модулей
   после этого прошла успешно (п.1).

### Матрица AC (без изменений относительно первого прогона)

Матрица покрытия из раздела выше остаётся валидной: тестовый код в коммите `8a9f4e1` не менялся
(правки только инфраструктурные), состав тестов идентичен — 33 теста, все PASS.

### Риски и вопросы (повторный прогон)

- Новых блокеров нет. Посторонние наблюдения из первого прогона (DDL MySQL/Oracle без живой СУБД,
  slf4j NOP-warning в testkit) остаются открытыми в рамках своих итераций.
- В рабочей копии есть незакоммиченное изменение `docs/tasks/ARCH-001/status.md` и untracked `.qwen/` —
  к коду отношения не имеют, tester их не трогал (кроме данного отчёта).