# ARCH-001 / IT-1 — Отчёт разработчика (доменная модель kwombo-model)

Дата: 2026-12-30. Ветка: `feature/ARCH-001-it1-model` (от `main`, HEAD `a820aa4`).

## Что сделано

Реализованы 7 records в `io.github.markellowww.kwombo.model` точно по Домен.md
(сигнатуры без изменений), план §3.3:

| Файл (`kwombo-model/src/main/java/io/github/markellowww/kwombo/model/`) | Содержимое |
|---|---|
| `TableRef.java` | record(schema, name), equals/hashCode от record — ключ Map |
| `CheckConstraint.java` | record(name, rawExpression) |
| `ColumnMeta.java` | record из 9 полей; `checks = List.copyOf` |
| `ForeignKeyMeta.java` | record составного FK; `isNullable(TableMeta)` — true только если ВСЕ sourceColumns nullable |
| `UniqueConstraintMeta.java` | record(name, columns); `List.copyOf` |
| `TableMeta.java` | агрегат таблицы; все 5 списков через `List.copyOf`; `columnByName(String)` — `orElseThrow(IllegalArgumentException)` с именем колонки и таблицы в сообщении |
| `SchemaModel.java` | record(tables); `Map.copyOf`; `get(TableRef)` — как в источнике (`tables.get(ref)`, null при отсутствии) |
| `package-info.java` | javadoc обновлён (убрана пометка placeholder) |

Immutable: все коллекции копируются в компактных конструкторах (`List.copyOf` / `Map.copyOf`),
`Objects.requireNonNull` на обязательных полях. Nullable по смыслу домена оставлены без
проверок: `ColumnMeta.nativeTypeName`, `ColumnMeta.defaultValueExpr`.

Тесты (`kwombo-model/src/test/java/io/github/markellowww/kwombo/model/DomainModelTest.java`,
без БД, 13 тестов в 4 @Nested-группах):
- **AC-3**: `columnByName` — существующая колонка возвращается (assertSame); `"missing"` → `IllegalArgumentException`.
- **AC-4**: составной FK — одна NOT NULL колонка (в обеих позициях) → `isNullable=false`; все nullable → `true`.
- `SchemaModel.get` — по ref и по value-equal ref; неизвестный ref → null.
- `TableRef` как ключ Map — value-equality, разные схемы не смешиваются.
- Immutability (6 тестов) — модификация возвращённых списков/мапы → `UnsupportedOperationException`;
  мутация исходных коллекций после конструирования не влияет на records (columns, checks, tables).

`ModelModuleSmokeTest` (IT-0) сохранён без изменений.

## Проверки (фактические)

| Команда | Результат |
|---|---|
| `gradlew.bat :kwombo-model:compileJava --no-daemon` | BUILD SUCCESSFUL (16s) |
| `gradlew.bat :kwombo-model:build --no-daemon` | BUILD SUCCESSFUL (9s); kwombo-model: **14 тестов, 0 failures, 0 errors, 0 skipped** (13 DomainModelTest + 1 smoke), по XML test-results |
| `gradlew.bat build --no-daemon` | BUILD SUCCESSFUL (21s), все 10 модулей, без Docker |

## Отклонения от источника / плана

1. `SchemaModel.get` возвращает `null` для отсутствующего ref — точно как в Домен.md
   (`return tables.get(ref)`); Objects.requireNonNull не добавлялся, чтобы не менять контракт.
2. `columnByName` бросает `IllegalArgumentException` (тип исключения в Домен.md не задан —
   выбран стандартный для «аргумент не найден»; зафиксировано тестом AC-3).
3. `Objects.requireNonNull` добавлен только на обязательные поля; `nativeTypeName` /
   `defaultValueExpr` допускают null (нет DEFAULT / неизвестный native type).
4. Новых зависимостей нет: kwombo-model по-прежнему JDK only; тесты на JUnit 5 из root-конфигурации.

Никакого JDBC (кроме enum `java.sql.JDBCType` из JDK) и логики других слоёв не добавлено.
Push/merge не выполнялись.