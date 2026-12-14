#!/usr/bin/env bash
set -euo pipefail

# Обычный режим: запустите сервис на чистой базе PostgreSQL.
# DEMO_MANAGED=true: PostgreSQL уже поднята через Compose; скрипт создаёт отдельную схему,
# запускает JAR, проверяет перезапуск и удаляет тестовую схему.
# Шаги идут в порядке, необходимом для проверки повтора предложения до закрытия V1;
# номера сценариев исходного ТЗ отмечены у шагов с другим порядком.
BASE_URL="${BASE_URL:-http://localhost:8080}"
RESPONSE="$(mktemp)"
server_pid=''
demo_dir=''
demo_schema=''
cleanup() {
  if [[ -n "$server_pid" ]]; then kill "$server_pid" 2>/dev/null || true; wait "$server_pid" 2>/dev/null || true; fi
  rm -f "$RESPONSE"
  if [[ -n "$demo_schema" ]]; then
    docker compose exec -T db psql -U team13 -d team13 -v ON_ERROR_STOP=1 -c "DROP SCHEMA IF EXISTS $demo_schema CASCADE" > /dev/null 2>&1 || true
  fi
  if [[ -n "$demo_dir" ]]; then rm -rf "$demo_dir"; fi
}
trap cleanup EXIT

start_managed() {
  local reset="$1"
  local occupied_status
  occupied_status="$(curl -sS --max-time 1 -o /dev/null -w '%{http_code}' "$BASE_URL/vacancies" 2>/dev/null || true)"
  if [[ "$occupied_status" != 000 && -n "$occupied_status" ]]; then
    echo "Порт $demo_port уже занят; задайте другой DEMO_PORT" >&2
    exit 1
  fi
  if [[ "$reset" == true ]]; then
    DB_URL="$demo_db_url" DB_USER=team13 DB_PASSWORD=team13 APP_PORT="$demo_port" APP_RESET_DB=true java -jar "$demo_jar" > "$demo_dir/server.log" 2>&1 &
  else
    DB_URL="$demo_db_url" DB_USER=team13 DB_PASSWORD=team13 APP_PORT="$demo_port" java -jar "$demo_jar" > "$demo_dir/server.log" 2>&1 &
  fi
  server_pid=$!
  local attempt status
  for attempt in {1..300}; do
    if ! kill -0 "$server_pid" 2>/dev/null; then break; fi
    status="$(curl -sS --max-time 1 -o "$RESPONSE" -w '%{http_code}' -H 'X-Role: recruiter' "$BASE_URL/vacancies" 2>/dev/null || true)"
    if [[ "$status" == 200 ]] && python3 -c 'import json,sys; x=json.load(sys.stdin); assert isinstance(x,list) and len(x)>=2' < "$RESPONSE" 2>/dev/null; then return; fi
    sleep 0.1
  done
  cat "$demo_dir/server.log" >&2
  echo 'Сервис не запустился' >&2
  exit 1
}

# Фиксированный порядок позволяет сравнить снимки строк и последовательностей после перезапуска.
snapshot_tables() {
  local table key rows
  for table in companies vacancies candidates applications application_history relocation_items; do
    case "$table" in
      companies) key=company_id ;;
      vacancies) key=vacancy_id ;;
      candidates) key=candidate_id ;;
      applications) key=application_id ;;
      application_history) key=history_id ;;
      relocation_items) key=item_id ;;
    esac
    rows="$(docker compose exec -T db psql -U team13 -d team13 -v ON_ERROR_STOP=1 -Atc "SELECT COALESCE(jsonb_agg(to_jsonb(t) ORDER BY t.$key), '[]'::jsonb)::text FROM $demo_schema.$table t")"
    printf '%s\t%s\n' "$table" "$rows"
  done
  docker compose exec -T db psql -U team13 -d team13 -v ON_ERROR_STOP=1 -Atc "SELECT COALESCE(jsonb_agg(to_jsonb(s) ORDER BY s.sequencename), '[]'::jsonb)::text FROM pg_sequences s WHERE s.schemaname='$demo_schema'"
}

if [[ "${DEMO_MANAGED:-false}" == true ]]; then
  demo_dir="$(mktemp -d)"
  demo_schema="demo_${RANDOM}_${RANDOM}"
  demo_port="${DEMO_PORT:-18081}"
  demo_jar="${DEMO_JAR:-target/hr-service-1.0.0.jar}"
  demo_db_url="jdbc:postgresql://localhost:${PG_PORT:-55432}/team13?currentSchema=$demo_schema"
  BASE_URL="http://localhost:$demo_port"
  docker compose exec -T db psql -U team13 -d team13 -v ON_ERROR_STOP=1 -c "CREATE SCHEMA $demo_schema" > /dev/null
  start_managed true
fi

request() {
  local expected="$1" method="$2" path="$3" role="$4" company="$5" body="${6:-}"
  local headers=(-H "X-Role: $role")
  if [[ -n "$company" ]]; then headers+=(-H "X-Company-Id: $company"); fi
  local status
  if [[ -n "$body" ]]; then
    status="$(curl -sS -o "$RESPONSE" -w '%{http_code}' -X "$method" "${headers[@]}" -H 'Content-Type: application/json' --data "$body" "$BASE_URL$path")"
  else
    status="$(curl -sS -o "$RESPONSE" -w '%{http_code}' -X "$method" "${headers[@]}" "$BASE_URL$path")"
  fi
  printf '%s %s -> %s\n' "$method" "$path" "$status"
  cat "$RESPONSE"
  printf '\n'
  if [[ "$status" != "$expected" ]]; then echo "Ожидался HTTP $expected" >&2; exit 1; fi
}

json_id() { python3 -c 'import json,sys; print(json.load(sys.stdin)[sys.argv[1]])' "$1" < "$RESPONSE"; }

echo '1. Создание карточек и валидация'
request 201 POST /vacancies company 1 '{"title":"Дизайнер","specialization":"Design","min_experience_years":1,"salary_budget_max":100000}'
request 400 POST /candidates recruiter '' '{"name":" ","specialization":"Design","experience_years":2,"salary_expectation":90000}'

echo '2. Подбор V1 и V2'
request 200 GET /vacancies/1/matches recruiter ''
python3 -c 'import json,sys; x=json.load(sys.stdin); assert [(v["candidate_id"],v["total_score"]) for v in x]==[(1,3),(2,2),(3,0)]' < "$RESPONSE"
request 200 GET /vacancies/2/matches recruiter ''
python3 -c 'import json,sys; x=json.load(sys.stdin); assert [(v["candidate_id"],v["total_score"]) for v in x]==[(1,1),(3,1),(2,0)]' < "$RESPONSE"
request 201 POST /candidates recruiter '' '{"name":"Тестовый кандидат","specialization":"Design","experience_years":2,"salary_expectation":90000}'

echo '3. Предложение и просмотр компанией'
request 201 POST /vacancies/1/applications recruiter '' '{"candidate_id":1}'
rejected_id="$(json_id application_id)"
request 200 GET /vacancies/1/applications company 1
python3 -c 'import json,sys; x=json.load(sys.stdin); assert len(x)==1 and x[0]["application_id"]==int(sys.argv[1]) and x[0]["status"]=="proposed" and x[0]["candidate"]["name"]=="Иван"' "$rejected_id" < "$RESPONSE"
request 200 GET /candidates/1 company 1

echo '4. Отказ с причиной'
request 400 POST "/applications/$rejected_id/reject" company 1 '{"reason":"   "}'
request 200 GET "/applications/$rejected_id" recruiter ''
python3 -c 'import json,sys; assert json.load(sys.stdin)["status"]=="proposed"' < "$RESPONSE"
request 200 POST "/applications/$rejected_id/reject" company 1 '{"reason":"Учебный отказ"}'
request 200 GET "/applications/$rejected_id/history" company 1
python3 -c 'import json,sys; x=json.load(sys.stdin); assert [v["to_status"] for v in x]==["proposed","rejected"] and x[1]["reason"]=="Учебный отказ"' < "$RESPONSE"

echo '5. Недопустимый переход'
request 201 POST /vacancies/1/applications recruiter '' '{"candidate_id":2}'
accepted_id="$(json_id application_id)"
request 409 POST "/applications/$accepted_id/confirm-offer" company 1
request 200 GET "/applications/$accepted_id" recruiter ''
python3 -c 'import json,sys; assert json.load(sys.stdin)["status"]=="proposed"' < "$RESPONSE"

echo '6. Принятие и офер; повтор без дублей'
request 200 POST "/applications/$accepted_id/accept" company 1
request 200 POST "/applications/$accepted_id/confirm-offer" company 1
request 409 POST "/applications/$accepted_id/confirm-offer" company 1
request 200 GET "/applications/$accepted_id/checklist" recruiter ''
python3 -c 'import json,sys; x=json.load(sys.stdin); assert [v["item_name"] for v in x]==["разрешение на работу","виза","жильё","первичное обустройство"] and all(not v["completed"] for v in x)' < "$RESPONSE"
item_id="$(python3 -c 'import json,sys; print(json.load(sys.stdin)[0]["item_id"])' < "$RESPONSE")"
second_item_id="$(python3 -c 'import json,sys; print(json.load(sys.stdin)[1]["item_id"])' < "$RESPONSE")"
request 200 GET "/applications/$accepted_id/history" recruiter ''
python3 -c 'import json,sys; assert len(json.load(sys.stdin))==3' < "$RESPONSE"

echo '7. Чек-лист и повторная отметка'
request 200 POST "/applications/$accepted_id/checklist/$item_id/complete" recruiter ''
request 200 POST "/applications/$accepted_id/checklist/$item_id/complete" recruiter ''
request 200 GET "/applications/$accepted_id/checklist" recruiter ''
python3 -c 'import json,sys; x=json.load(sys.stdin); assert len(x)==4 and sum(v["completed"] for v in x)==1' < "$RESPONSE"

echo '8. Раннее закрытие другой вакансии (сценарий ТЗ 9)'
request 409 POST /vacancies/2/close recruiter ''

echo '9. Проверка прав другой компании (сценарий ТЗ 10)'
request 403 GET /vacancies/1 company 2
request 403 GET /vacancies/1/applications company 2
request 403 GET /candidates/1 company 2
request 403 POST "/applications/$accepted_id/start" company 1
request 403 POST /vacancies/1/close company 1
request 403 POST /candidates company 1 '{"name":"X","specialization":"Java","experience_years":1,"salary_expectation":1}'
request 403 GET /vacancies/1/matches company 1
request 403 GET "/applications/$accepted_id/checklist" company 1
request 403 POST "/applications/$accepted_id/checklist/$item_id/complete" company 1
request 403 POST "/applications/$accepted_id/accept" recruiter ''
request 403 POST "/applications/$accepted_id/reject" recruiter '' '{"reason":"X"}'
request 403 POST "/applications/$accepted_id/confirm-offer" recruiter ''
request 403 GET /vacancies company 999

echo '10. Повторное предложение и ошибочные поля (сценарий ТЗ 11)'
request 409 POST /vacancies/1/applications recruiter '' '{"candidate_id":2}'
request 400 POST /vacancies company 1 '{"title":"X","specialization":"Java","min_experience_years":1.5,"salary_budget_max":100}'
request 404 POST /vacancies/999/applications recruiter '' '{"candidate_id":1}'
request 404 POST /vacancies/3/applications recruiter '' '{"candidate_id":999}'
request 201 POST /vacancies/3/applications recruiter '' '{"candidate_id":1}'

echo '11. Выход, закрытие, запрет переходов, доступность чек-листа (сценарий ТЗ 8)'
request 200 POST "/applications/$accepted_id/start" recruiter ''
request 200 POST /vacancies/1/close recruiter ''
request 409 POST /vacancies/1/applications recruiter '' '{"candidate_id":3}'
request 409 POST "/applications/$rejected_id/accept" company 1
request 200 GET "/applications/$accepted_id/checklist" recruiter ''
request 200 POST "/applications/$accepted_id/checklist/$second_item_id/complete" recruiter ''
request 200 GET "/applications/$accepted_id/checklist" recruiter ''
python3 -c 'import json,sys; x=json.load(sys.stdin); assert len(x)==4 and sum(v["completed"] for v in x)==2' < "$RESPONSE"
request 409 GET /vacancies/1/matches recruiter ''
request 200 GET /vacancies/1/applications company 1
python3 -c 'import json,sys; x=json.load(sys.stdin); assert len(x)==2 and [v["status"] for v in x]==["rejected","started"]' < "$RESPONSE"

echo '12. Сводки и сохранность'
request 200 GET /analytics/summary recruiter ''
python3 -c 'import json,sys; x=json.load(sys.stdin); assert x["vacancies"]=={"open":2,"closed":1} and x["applications"]=={"proposed":1,"accepted":0,"rejected":1,"offer_confirmed":0,"started":1}' < "$RESPONSE"
request 200 GET /analytics/summary company 2
python3 -c 'import json,sys; x=json.load(sys.stdin); assert x["vacancies"]=={"open":1,"closed":0} and all(v==0 for v in x["applications"].values())' < "$RESPONSE"
request 200 GET /analytics/vacancies recruiter ''
request 200 GET /vacancies/1/applications/export.csv company 1
if [[ "${DEMO_MANAGED:-false}" == true ]]; then
  before_restart="$(snapshot_tables)"
  kill "$server_pid"; wait "$server_pid" 2>/dev/null || true; server_pid=''
  if [[ "${DEMO_RECREATE_DB:-false}" == true ]]; then
    docker compose down > /dev/null
    docker compose up -d --wait db > /dev/null
    [[ "$before_restart" == "$(snapshot_tables)" ]] || { echo 'Данные изменились после пересоздания контейнера PostgreSQL' >&2; exit 1; }
    echo 'Снимок всех таблиц и последовательностей после перезапуска PostgreSQL совпал.'
  fi
  start_managed false
  [[ "$before_restart" == "$(snapshot_tables)" ]] || { echo 'Данные изменились после перезапуска приложения' >&2; exit 1; }
  echo 'Снимок всех таблиц и последовательностей после перезапуска приложения совпал.'
  request 200 GET /vacancies/1 recruiter ''
  python3 -c 'import json,sys; assert json.load(sys.stdin)["status"]=="closed"' < "$RESPONSE"
  request 200 GET "/applications/$accepted_id" recruiter ''
  python3 -c 'import json,sys; assert json.load(sys.stdin)["status"]=="started"' < "$RESPONSE"
  request 200 GET "/applications/$accepted_id/history" recruiter ''
  python3 -c 'import json,sys; assert len(json.load(sys.stdin))==4' < "$RESPONSE"
  request 200 GET "/applications/$accepted_id/checklist" recruiter ''
  python3 -c 'import json,sys; assert len(json.load(sys.stdin))==4' < "$RESPONSE"
fi
echo 'Все HTTP-проверки завершены.'
