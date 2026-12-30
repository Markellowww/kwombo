# ARCH-001 — статус

| Этап | Статус | Комментарий |
|---|---|---|
| Постановка задачи | DONE | task.md создан, решения пользователя зафиксированы (Java 17+, Gradle DDD, CLI first) |
| architect → plan.md | DONE | plan.md готов: вариант A, 10 модулей, SPI диалектов, 14 итераций IT-0…IT-13, 42 критерия приёмки |
| Одобрение плана человеком | DONE | 2026-12-30: план одобрен; проект переименован в kwombo, пакет io.github.markellowww.kwombo; picocli, seed/deferred, многоколоночный DeferredUpdate, MySQL 8.0.16+/Oracle 21c+ — подтверждены; M-7 акцептован |
| developer (IT-0: скелет Gradle + testkit DDL) | DONE | Ветка feature/ARCH-001-it0-skeleton; BUILD SUCCESSFUL |
| tester | DONE | AC-1 PASS, AC-2 PASS: 33 теста, 0 failures (Testcontainers PG живьём) |
| reviewer / security | DONE (APPROVED) | Цикл 1/3: B-1 exec-бит исправлен. Цикл 2/3: фикс CI (testcontainers 1.21.4 + slf4j binding), reviewer APPROVED повторно |
| documenter / github-devops (draft PR) | DONE | Draft PR #1: https://github.com/Markellowww/kwombo/pull/1 (base main). Дефолтная ветка main. Remote обновлён на kwombo. CI: unit PASS, integration PASS |

**Что дальше:** IT-2 завершена по конвейеру: developer (7cb5aab) → tester (4413b02) → reviewer NEEDS_FIX (F1/F2 major, F3–F5 minor) → developer фиксы (edf057c) → tester повтор (b1601f8, a048314; 146 тестов, 0 failures, AC-5…AC-8 PASS) → reviewer APPROVED. Ветка feature/ARCH-001-it2-introspection готова к push + draft PR (разрешено человеком; merge — только человек).

## Заметки для следующих итераций
- IT-2: инвариант FK (непустые sourceColumns, равенство длин source/target) — решением архитектора (minor ревью IT-1).
- IT-3/IT-5: детерминированный обход SchemaModel.tables (Map.copyOf не гарантирует порядок итерации) — важно для seed/AC-18.

## Примечания
- Корневая причина падения CI: Docker Engine 29 на ubuntu-runner требует API ≥ 1.40; testcontainers 1.21.3 слал 1.32. Фикс: bump до 1.21.4 (коммиты 0342eaa, 86e76ef).
- Minor из ревью (не блокируют): устаревшая ячейка 1.21.3 в таблице it0-report.md; заякорить scratch-ignore паттерны; M-3/M-4/M-8 отложены на следующие итерации.
- gh CLI установлен и авторизован (аккаунт Markellowww).