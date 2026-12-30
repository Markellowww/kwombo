# ARCH-001: Архитектура dbfaker — библиотеки генерации тестовых данных

## Цель
Спроектировать полноценную архитектуру проекта на основе заметок пользователя:
доменная модель, roadmap разработки, дополнительные требования.

## Входные материалы (attachments, читать обязательно)
- Доменная модель: `C:\Users\Markellowww\.craft-agent\workspaces\dbfaker\sessions\261230-memory\attachments\98867963-ea4e-4ad3-9856-664a1385005c_Домен.md`
- Дополнительные требования: `C:\Users\Markellowww\.craft-agent\workspaces\dbfaker\sessions\261230-memory\attachments\dd0cfdba-6a12-4e6b-8607-75c55ebe93c6_Мысли в слух.md`
- Roadmap (этапы 0–12): `C:\Users\Markellowww\.craft-agent\workspaces\dbfaker\sessions\261230-memory\attachments\a2edb46a-48df-4738-9f8c-9e0bbcba172d_README.md.md`

## Суть проекта
Java-библиотека (+ отдельное .jar-приложение), которая по схеме БД через JDBC metadata
строит граф зависимостей таблиц (FK) и генерирует консистентные тестовые данные
с учётом FK, NOT NULL, UNIQUE, CHECK. Интеграция с Flyway/Liquibase. Курсовая работа.

## Зафиксированные решения пользователя
1. Язык: **Java 17+** (records), НЕ Kotlin (roadmap в шапке говорит Kotlin — устарело).
2. Сборка: **Gradle multi-module**, чёткое разделение по DDD-модулям.
3. Использование: и как **библиотека**, и как отдельный **.jar-приложение**.
4. Демонстрация: **CLI сначала**, веб-UI (Spring Boot) — опциональный модуль позже;
   архитектура должна предусматривать оба.
5. СУБД: **PostgreSQL, MySQL, Oracle** (диалект-специфика изолирована; Testcontainers).
6. Тесты: Testcontainers для интеграционных, unit — на чистых SchemaModel-фикстурах.

## Ключевые слои (из roadmap)
model (records) → introspection (JDBC + CheckConstraintReader по диалектам) →
DependencyGraph (циклы, self-ref, deferred FK) → генерация (GeneratorRegistry:
override → эвристика по имени/DataFaker → по типу; UniquenessTracker; CHECK-regex) →
InsertPlanner (InsertPlan, DeferredUpdate) → export (SqlScriptExporter / JdbcDirectExecutor) →
фасад TestDataGenerator + GenerationPolicy → адаптеры flyway/liquibase → cli / web-ui.

## Ограничения
- Репозиторий пустой (только .git) — проектируем с нуля.
- Не писать код приложения на этом этапе, только план архитектуры.
- Учесть нюансы roadmap: составные FK, self-reference, non-nullable циклы
  (UnresolvableCycleException), автоинкремент + getGeneratedKeys при прямом выполнении,
  DEFERRABLE constraints в PostgreSQL.

## Ожидаемый результат
`docs/tasks/ARCH-001/plan.md`: структура Gradle-модулей, пакеты, публичный API,
границы модулей и зависимости между ними, стратегия диалектов, стратегия тестирования,
критерии готовности для последующих этапов реализации (по этапам roadmap).

## Решения по итогам ревью плана (2026-12-30)

План (`plan.md`) ОДОБРЕН человеком. Принятые решения по открытым вопросам §10:

1. **Переименование проекта**: dbfaker → **kwombo**. Базовый пакет **`io.github.markellowww.kwombo`**
   (вместо io.github.dbfaker). Все Gradle-модули: `kwombo-model`, `kwombo-core`,
   `kwombo-dialect-postgres/mysql/oracle`, `kwombo-adapter-flyway/liquibase`, `kwombo-cli`,
   `kwombo-testkit`, будущий `kwombo-web`. Пакеты: `io.github.markellowww.kwombo.model` /
   `.core.*` / `.dialect.*` / `.adapter.*` / `.cli` / `.testkit`. CLI-команда и fat-jar:
   `kwombo` (`kwombo-cli-all.jar`), точка входа `io.github.markellowww.kwombo.cli.Main`.
   SPI-файл `META-INF/services/io.github.markellowww.kwombo.core.spi.SqlDialect`.
   Имя корневого каталога репозитория остаётся `dbfaker` (GitHub-репозиторий человек переименует сам).
2. **CLI на picocli** — подтверждено.
3. **`seed` и `wrapInDeferredTransaction` в `GenerationPolicy`** — подтверждено.
4. **Многоколоночный `DeferredUpdate`** — подтверждено.
5. **Минимальные версии СУБД**: MySQL 8.0.16+, Oracle 21c+/23ai Free — подтверждено.