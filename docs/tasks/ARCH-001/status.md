# ARCH-001 — статус

| Этап | Статус | Комментарий |
|---|---|---|
| Постановка задачи | DONE | task.md создан, решения пользователя зафиксированы (Java 17+, Gradle DDD, CLI first) |
| architect → plan.md | DONE | plan.md готов (~460 строк): вариант A, 10 модулей, SPI диалектов, 14 итераций IT-0…IT-13, 42 критерия приёмки |
| Одобрение плана человеком | DONE | 2026-12-30: план одобрен; проект переименован в kwombo, пакет io.github.markellowww.kwombo; picocli, seed/deferred, многоколоночный DeferredUpdate, MySQL 8.0.16+/Oracle 21c+ — подтверждены |
| developer (IT-0: скелет Gradle + testkit DDL) | IN_PROGRESS | Ветка feature/ARCH-001-it0-skeleton |
| tester | PENDING | |
| reviewer / security | PENDING | |
| documenter / github-devops (draft PR) | PENDING | |

**Что дальше:** архитектор готовит plan.md, затем показываем план человеку и ждём «ок».