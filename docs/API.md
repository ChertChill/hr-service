# REST API

Все поля JSON используют `snake_case`. В каждом запросе укажите `X-Role: recruiter` либо `X-Role: company`; для компании нужен существующий `X-Company-Id`. Успешные ответы имеют `Content-Type: application/json; charset=utf-8`, кроме CSV. Используются числовые ID.

| Метод | Путь | Роль | Успех | Возможные ошибки |
|---|---|---|---:|---|
| POST | `/vacancies` | company | 201 | 400, 403 |
| GET | `/vacancies` | обе | 200 | 400, 403 |
| GET | `/vacancies/{id}` | обе | 200 | 400, 403, 404 |
| GET | `/vacancies/{id}/applications` | обе | 200 | 400, 403, 404 |
| POST | `/candidates` | recruiter | 201 | 400, 403 |
| GET | `/candidates` | recruiter | 200 | 400, 403 |
| GET | `/candidates/{id}` | обе | 200 | 400, 403, 404 |
| GET | `/vacancies/{id}/matches` | recruiter | 200 | 400, 403, 404, 409 |
| POST | `/vacancies/{id}/applications` | recruiter | 201 | 400, 403, 404, 409 |
| GET | `/applications/{id}` | обе | 200 | 400, 403, 404 |
| POST | `/applications/{id}/accept` | company-владелец | 200 | 400, 403, 404, 409 |
| POST | `/applications/{id}/reject` | company-владелец | 200 | 400, 403, 404, 409 |
| POST | `/applications/{id}/confirm-offer` | company-владелец | 200 | 400, 403, 404, 409 |
| POST | `/applications/{id}/start` | recruiter | 200 | 400, 403, 404, 409 |
| POST | `/vacancies/{id}/close` | recruiter | 200 | 400, 403, 404, 409 |
| GET | `/applications/{id}/history` | обе | 200 | 400, 403, 404 |
| GET | `/applications/{id}/checklist` | recruiter | 200 | 400, 403, 404 |
| POST | `/applications/{id}/checklist/{itemId}/complete` | recruiter | 200 | 400, 403, 404 |
| GET | `/analytics/summary` | обе | 200 | 400, 403 |
| GET | `/vacancies/{id}/applications/export.csv` | обе | 200 | 400, 403, 404 |
| GET | `/analytics/vacancies` | обе | 200 | 400, 403 |

Для всех маршрутов также возможна внутренняя ошибка 500; неверный метод на известном пути даёт 405, неизвестный путь — 404.

## Тела запросов

```json
POST /vacancies
{"title":"Java-разработчик","specialization":"Java","min_experience_years":3,"salary_budget_max":200000}

POST /candidates
{"name":"Иван","specialization":"Java","experience_years":4,"salary_expectation":180000}

POST /vacancies/1/applications
{"candidate_id":1}

POST /applications/1/reject
{"reason":"Недостаточный опыт"}
```

`company_id` при создании вакансии берётся только из заголовка, значение в теле игнорируется. Строки обрезаются по краям. Опыт — целое неотрицательное число, бюджет и ожидания — положительные числа в [диапазоне PostgreSQL 16 `NUMERIC`](https://www.postgresql.org/docs/16/datatype-numeric.html). Числа вне этого диапазона получают 400 с указанием поля. Строки вместо чисел, дробный опыт, некорректный JSON, лишний текст после JSON-объекта и повторяющиеся ключи отклоняются.

## Форматы ответов

- Карточка вакансии: `vacancy_id`, `company_id`, `title`, `specialization`, `min_experience_years`, `salary_budget_max`, `status`, `created_at`, `closed_at`.
- Карточка кандидата: `candidate_id`, `name`, `specialization`, `experience_years`, `salary_expectation`, `created_at`.
- Кандидатура: `application_id`, `vacancy_id`, `candidate_id`, `status`, `created_at`, `updated_at`. Список кандидатур вакансии дополнительно содержит объект `candidate`.
- Подбор: массив объектов `{candidate_id,name,total_score,criteria:[{criterion,score,matched,explanation}]}`. Сортировка по `total_score` убыванию, затем по `candidate_id` возрастанию.
- История: массив объектов `{history_id,application_id,from_status,to_status,actor_role,actor_company_id,reason,created_at}`.
- Чек-лист: массив объектов `{item_id,application_id,item_name,completed,completed_at}`. До офера возвращается пустой массив.
- Аналитика: `{"vacancies":{"open":0,"closed":0},"applications":{"proposed":0,"accepted":0,"rejected":0,"offer_confirmed":0,"started":0}}`. Все ключи присутствуют всегда.
- Дополнительная аналитика: массив `{vacancy_id,application_count}` по доступным вакансиям.
- CSV: UTF-8, заголовок `application_id,candidate_id,candidate_name,status`, текстовые поля в кавычках, внутренние кавычки удваиваются.

Ошибка: `{"error":"CONFLICT","message":"Вакансия закрыта","details":[]}`. При ошибке валидации `details` содержит элементы `{field,message}` для всех некорректных полей; ошибка синтаксиса JSON указывает поле `body`. Код 400 — неверные заголовки, JSON или поля; 403 — запрещённая роль, чужие данные либо неизвестная компания; 404 — неизвестный объект или путь; 409 — повторное предложение либо недопустимый переход. Ошибка 500 не раскрывает технические подробности в ответе.

## Порядок проверок и решения по неоднозначностям

Для распознанного маршрута проверяются заголовки, роль, существование объекта, принадлежность компании, тело запроса и допустимость перехода. На маршрутах, где ID связанного объекта находится в теле, сначала проверяется его формат, затем существование.

Компания может прочитать кандидата после предложения на любую из своих вакансий независимо от статуса кандидатуры. Повторная отметка пункта чек-листа возвращает 200 с уже выполненным пунктом; повторное подтверждение офера даёт 409. Неизвестный маршрут и неверный HTTP-метод определяются до разбора заголовков.
