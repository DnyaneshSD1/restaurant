# Development

You need Docker, Java 21, Maven 3.9, Node 22 and, for the apps, Flutter 3.50. The document generator also needs Python 3 with PyYAML, and `psql`.

## Run it

```sh
cp .env.example .env                 # then change the passwords
docker compose up -d                 # PostgreSQL, Redis, Kafka, storage, mail

set -a; . ./.env; set +a             # load the passwords into this shell
cd backend && SPRING_PROFILES_ACTIVE=local mvn spring-boot:run

cd web && npm ci && npm run dev      # http://localhost:5173, design reference at /design
```

Or run the API and website in containers: `docker compose --profile app up --build`.

| Service | Address |
|---|---|
| API health | http://localhost:8080/actuator/health |
| Website in containers | http://localhost:3000 |
| Mail inbox | http://localhost:8025 |
| PostgreSQL, Redis, Kafka, S3 | localhost 5432, 6379, 9092, 9090 |

Flutter creates its own platform folders once: `cd mobile && flutter create --platforms=android,ios --org com.platform .`, then `flutter run -t lib/main_staff.dart`.

## Change something

| To change | Do this |
|---|---|
| The database | Add a new `V11__...sql`; never edit one that has been released. Add a rule to `db/tests`. Run `python3 tools/generate_docs.py` |
| A plan, feature or permission | Same: these are rows, so they need a migration and no code |
| The API | Edit `api/openapi.yaml` first, then `cd web && npm run api:types` |
| A colour or size | Edit `tokens/tokens.json`, then `cd web && npm run tokens`. Poor contrast fails the build |

## Test it

| What | Command |
|---|---|
| Database rules | `sh db/migrate-local.sh` against an empty server prepared by `sh infra/postgres/init-roles.sh`. CI shows the exact steps |
| Backend | `cd backend && mvn verify` (Docker must be running) |
| Web | `cd web && npm run typecheck && npm test && npm run build` |
| Contract | `npx @redocly/cli@2 lint api/openapi.yaml` |

## Environments

`local`, `dev`, `staging` and `prod` are Spring profiles. Deployed ones log as JSON and take every password from the secrets manager. Nothing secret belongs in this repository.
