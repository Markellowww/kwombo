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

### 8. Инвариант непустых FK-колонок отложен в IT-2
`ForeignKeyMeta` осознанно не валидирует вырожденные входы (контракт Домен.md не расширять):
пустые `sourceColumns` → `isNullable` даёт vacuous true (`allMatch` на пустом stream);
mismatch длин source/target не проверяется; дубликаты имён колонок в `TableMeta` допустимы
(`columnByName` берёт первую). Поведение закреплено тестами `DomainModelEdgeCasesTest`.
Инвариант (непустые списки, равенство длин) — решением архитектора в IT-2;
introspector не должен порождать такие объекты.

### 9. IllegalArgumentException в columnByName — выбранный контракт
Домен.md не задаёт тип исключения для отсутствующей колонки. Выбран
`IllegalArgumentException` (стандартный для «аргумент не найден»), сообщение содержит
имя колонки и таблицы; закреплено тестом AC-3 и принято тестировщиком.
Смежные решения контракта: `SchemaModel.get(unknownRef)` → null (точно как в Домен.md),
но `get(null)` → NPE (следствие `Map.copyOf`, не принимает null-ключи даже на чтение);
`columnByName(null)` → NPE (`Objects.requireNonNull`).