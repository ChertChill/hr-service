# Архитектура

PostgreSQL запускается отдельно через `compose.yaml`. Java-приложение подключается к ней через JDBC. `ApiServer` выбирает маршрут, читает роль через `Actor`, вызывает сервис нужного сценария и преобразует результат или ошибку в HTTP-ответ.

| Сервис | Ответственность |
|---|---|
| `VacancyService` | Создание, просмотр и закрытие вакансий, подбор кандидатов |
| `CandidateService` | Создание и просмотр карточек кандидатов |
| `ApplicationService` | Предложение кандидатур, переходы статусов, история, списки и CSV |
| `RelocationService` | Создание, чтение и отметка пунктов чек-листа |
| `AnalyticsService` | Сводка по статусам и подсчёт кандидатур по вакансиям |

`RequestFields` разбирает JSON и проверяет поля. `HiringAccess` проверяет существование и владельца вакансии или кандидатуры. `HiringRepository` читает карточки, а `Matcher` и `Transitions` применяют правила без зависимости от HTTP и базы данных.

`Database` управляет JDBC-соединениями и транзакциями. При старте она выполняет `schema.sql` и при необходимости расширяет старые столбцы зарплат до `NUMERIC` без заданного масштаба. `DemoData` загружает синтетические записи в пустые таблицы в рамках той же транзакции.

**Для предложения, перехода статуса и закрытия** блокируется строка вакансии через `SELECT ... FOR UPDATE`. Для перехода дополнительно блокируется строка кандидатуры. Условное обновление статуса проверяет число изменённых строк.

**При подтверждении офера** `ApplicationService` передаёт `RelocationService` то же JDBC-соединение. Новый статус, запись истории и четыре пункта чек-листа фиксируются одним `commit`.

**При ошибке** `Database` откатывает их вместе. Уникальные ограничения предотвращают повтор пары «вакансия — кандидат» и повтор названия пункта в одном чек-листе.

## Схема данных

```mermaid
erDiagram
  companies ||--o{ vacancies : owns
  vacancies ||--o{ applications : receives
  candidates ||--o{ applications : offered
  applications ||--o{ application_history : records
  applications ||--o{ relocation_items : includes
  companies { bigint company_id PK
              varchar name }
  vacancies { bigint vacancy_id PK
              bigint company_id FK
              varchar title
              varchar specialization
              int min_experience_years
              numeric salary_budget_max
              varchar status
              varchar created_at
              varchar closed_at }
  candidates { bigint candidate_id PK
               varchar name
               varchar specialization
               int experience_years
               numeric salary_expectation
               varchar created_at }
  applications { bigint application_id PK
                 bigint vacancy_id FK
                 bigint candidate_id FK
                 varchar status
                 varchar created_at
                 varchar updated_at }
  application_history { bigint history_id PK
                        bigint application_id FK
                        varchar from_status
                        varchar to_status
                        varchar actor_role
                        bigint actor_company_id FK
                        varchar reason
                        varchar created_at }
  relocation_items { bigint item_id PK
                     bigint application_id FK
                     varchar item_name
                     boolean completed
                     varchar completed_at }
```

Временные значения — строки в UTC. Бюджет и ожидания — условные месячные единицы без конвертации.

## Статусы

```mermaid
stateDiagram-v2
  [*] --> proposed: recruiter предлагает
  proposed --> accepted: company принимает
  proposed --> rejected: company отклоняет с причиной
  accepted --> offer_confirmed: company подтверждает офер
  offer_confirmed --> started: recruiter отмечает выход
  rejected --> [*]
  started --> [*]
```

Вакансия меняется `open → closed` вручную рекрутером после появления хотя бы одной кандидатуры `started`. После закрытия переходы кандидатур запрещены; ранее созданный чек-лист остаётся доступным.
