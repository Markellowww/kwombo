# Конвенции kwombo (принято на ARCH-001 / IT-0, дополнено IT-1, IT-2, IT-3)

Источники: `docs/tasks/ARCH-001/task.md` (решения человека 2026-12-30), `plan.md`,
`it1-report.md` / `it1-test-report.md` (решения контракта модели, приняты тестировщиком),
`it2-report.md` / `it2-test-report.md` (паттерны тестирования и логирования IT-2),
`it3-report.md` / `it3-test-report.md` (фикстуры графа и таймауты IT-3),
`build.gradle.kts`, `gradle/libs.versions.toml`, `.gitattributes`, `.github/workflows/build.yml`.

## Язык и код
- **Java 17** (Gradle toolchain 17, авто-провижининг через foojay-resolver-convention 0.8.0). НЕ Kotlin.
- Доменная модель — **records**, списки через `List.copyOf` (immutable).
- **Защитные копии в компактных конструкторах records** (IT-1): все коллекции —
  `List.copyOf` / `Map.copyOf` прямо в компактном конструкторе (двойная защита: мутация
  исходной коллекции не влияет на record, возвращённая коллекция немодифицируема);
  `Objects.requireNonNull` на обязательных полях. Проверять тестами обе стороны.
- **Nullable по смыслу домена** (IT-1): `ColumnMeta.nativeTypeName` (неизвестный native type)
  и `ColumnMeta.defaultValueExpr` (нет DEFAULT) допускают null — без requireNonNull,
  документировать в javadoc. Остальные поля обязательны.
- Базовый пакет **`io.github.markellowww.kwombo`**; подпакеты `.model`, `.core.*` (spi/introspection/graph/generation/plan/export/api), `.dialect.postgres|mysql|oracle`, `.adapter.flyway|liquibase`, `.cli`, `.testkit`.
- Логирование — SLF4J API (`slf4j-api` в core); в тестах binding `slf4j-simple` через `testRuntimeOnly` (см. lessons.md №3).
- **WARN при деградации/fallback** (IT-2): `DialectRegistry` (не найден диалект → GenericDialect),
  `NoOpCheckConstraintReader` (нет CHECK-ридера), `JdbcSchemaIntrospector` (неатрибутованные CHECK —
  WARN со списком constraint-имён; неизвестный JDBC-код типа → OTHER + WARN). Без персональных данных.
  WARN-факт в тестах проверяется по system-err XML-отчётов / перехвату System.err (slf4j-simple).

## Сборка
- **Gradle 8.14.3** (wrapper), **Kotlin DSL**, multi-module; все версии — только в **version catalog** `gradle/libs.versions.toml`.
- group `io.github.markellowww`, version `0.1.0-SNAPSHOT`.
- root build: `java-library` в subprojects, root — только `shadow apply false`; accessor `libs` внутри `subprojects {}` недоступен — захватывается в `val catalog`.
- Ключевые зафиксированные версии (toml): JUnit 5.12.2, datafaker 2.4.4, **Testcontainers 1.21.4**, picocli 4.7.7, flyway 11.7.2, liquibase 4.31.1, postgresql 42.7.5, mysql-connector-j 9.2.0, ojdbc11 23.7.0.25.01, archunit 1.3.0, slf4j 2.0.17, shadow 8.3.6.

## Testcontainers 1.21.4 — не откатывать ниже
- **Docker Engine ≥ 29 требует API ≥ 1.40.** Testcontainers ≤ 1.21.3 по умолчанию шлёт API 1.32 → HTTP 400 → «Could not find a valid Docker environment» на CI-runner'ах. 1.21.4 использует default API 1.44 с fallback на 1.32. Подробности: lessons.md №2, комментарий в `gradle/libs.versions.toml`.

## Тесты
- JUnit 5 tags + Gradle tasks (корневой `build.gradle.kts`):
  - `test` — unit, **исключает** теги `integration` и `oracle`; `build` работает **без Docker**;
  - `integrationTest` — includeTags `integration` (Testcontainers, нужен Docker);
  - `oracleTest` — includeTags `oracle`, `onlyIf` `-PoracleTests` (тяжёлый образ, вручную; в CI не гоняется).
- Интеграционные тесты — независимы: каждый накатывает DDL в собственную свежую схему (random name + search_path), без Thread.sleep и зависимости от порядка.
- **Unit-тесты JDBC — JDK-прокси `DatabaseMetaData`/`Connection`/`ResultSet`** (IT-2,
  `JdbcSchemaIntrospectorTest`, `DialectRegistryTest`): без mock-библиотек и без БД, новых
  зависимостей нет. Фикстура обязана честно эмулировать семантику драйвера (LIKE-паттерны с
  escape, KEY_SEQ, счётчики вызовов) — иначе баги экранирования не воспроизводятся (lessons.md №10).
- Unit — на чистых SchemaModel-фикстурах testkit; ArchUnit-правила пакетов core — с IT-7.
- **Unit-тесты графа/планировщика — на `SchemaFixtures` (testkit, IT-3)**: готовые фикстуры
  `linearChain()/selfReference()/nullableCycle()/requiredCycle()/mixedCycle()/nullableFkOutsideSchema()/requiredFkOutsideSchema()`
  + билдеры `table()/column()/fk()/assemble()` для кастомных схем (зеркалирование incomingFks
  как в introspector; имена совпадают с DDL песочницы). Без БД и новых зависимостей.
- **Таймауты на цикл-тесты (IT-3, lessons №19)**: любой тест на сценарий потенциального hang
  (разрыв циклов, параллельные FK) — только под `assertTimeoutPreemptively(Duration.ofSeconds(10))`;
  concurrency-проверки — `invokeAll(tasks, 20, TimeUnit.SECONDS)`, без Thread.sleep.
  Регрессионный тест обязан реально воспроизводить проблемный путь (фикстура подбирается так,
  чтобы багованный код шёл именно по нему), иначе он зелёный и на баге.

## Git / Windows
- **gradlew должен иметь exec-бит в индексе** (`100755`): при коммите с Windows — `git update-index --chmod=+x gradlew` (проверка `git ls-files -s gradlew`).
- `.gitattributes`: `gradlew text eol=lf`, `*.bat text eol=crlf`, `*.sql text eol=lf`, `gradle/wrapper/gradle-wrapper.jar binary`.
- Ветки итераций: **`feature/ARCH-001-it<N>-<slug>`**, отдельный PR на итерацию; merge — только человек. Ветки документации: `docs/ARCH-001-<slug>`.

## CI (`.github/workflows/build.yml`)
- `permissions: contents: read`; триггеры: push в `main` + pull_request.
- job **unit**: `./gradlew build --no-daemon` (без Docker), Temurin 17, ubuntu-latest.
- job **integration** (`needs: unit`): шаг «Verify Docker» (`docker version/info`, socket), затем `./gradlew integrationTest --no-daemon --info` — при падении диагностика Testcontainers видна в логе.
- Test reports — upload-artifact `if: always()`.
- Oracle в CI не запускается (план §8): только `oracleTest -PoracleTests` локально.