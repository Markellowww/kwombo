# ARCH-001 — статус

| Этап | Статус | Комментарий |
|---|---|---|
| Постановка задачи | DONE | task.md создан, решения пользователя зафиксированы (Java 17+, Gradle DDD, CLI first) |
| architect → plan.md | DONE | plan.md готов (~460 строк): вариант A, 10 модулей, SPI диалектов, 14 итераций IT-0…IT-13, 42 критерия приёмки |
| Одобрение плана человеком | DONE | 2026-12-30: план одобрен; проект переименован в kwombo, пакет io.github.markellowww.kwombo; picocli, seed/deferred, многоколоночный DeferredUpdate, MySQL 8.0.16+/Oracle 21c+ — подтверждены |
| developer (IT-0: скелет Gradle + testkit DDL) | DONE | Ветка feature/ARCH-001-it0-skeleton, коммит ba455a1; BUILD SUCCESSFUL |
| tester | DONE | AC-1 PASS, AC-2 PASS (Docker доступен): 33 теста, 0 failures; коммит f93f313 (фиксы тестов) |
| reviewer / security | DONE (APPROVED) | Цикл 1/3: B-1 исправлен (8a9f4e1), tester повторно 33/33 PASS, reviewer APPROVED. Условия: зелёный CI на PR; акцепт человеком M-7 |
| documenter / github-devops (draft PR) | PENDING | Вопрос человеку: push ветки + draft PR; в репозитории нет ветки main |

**Что дальше:** IT-0 одобрена, M-7 акцептован человеком (2026-12-30). github-devops: main из корневого коммита 6e90ed5, push feature-ветки, draft PR, проверка CI. Затем IT-1 (доменная модель). Merge — только человек.