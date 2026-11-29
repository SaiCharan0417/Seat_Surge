# SeatSurge backend (Spring Boot 3, Java 21, Maven)

Stateless API for the flash sale. Run **two copies** (8081, 8082) behind the FastAPI gateway (8080).
All shared state is in Redis (seat map, holds, queue, rate limits, idempotency) and PostgreSQL (orders, tickets, charges).
No Redisson / Bucket4j / Spring Session: the locking, queue, limiter and fan-out are our own Lua scripts and code.

> **Read this first: build status.** The sandbox this was written in cannot reach Maven Central, so `mvn package`
> has **not** been run on this project. What *was* verified here: the 12 Lua scripts against a real Redis 7
> (`python tools/lua_test.py`, 36/36), the pure-Java parts (bot model, token signing, circuit breaker, latency recorder, venue rules)
> with `javac` (35/35, F1 0.953), and all Spring classes type-check against hand-written API stubs.
> The first `mvn clean package` on your machine is the real compile. If it prints errors, send them over, they will be small.

## 1. Prerequisites (Windows)
* JDK 21 and Maven 3.9+ (`java -version`, `mvn -v`)
* **Redis** on `localhost:6379`. Windows options: Memurai (free developer edition) or WSL (`sudo apt install redis-server && redis-server`).
* **PostgreSQL**: `createdb seatsurge` (user `postgres`, password `postgres` by default; override with `DB_USER`, `DB_PASSWORD`, `DB_URL`).
  No Postgres? Use H2: add `h2` as the second argument of the run script. Tables are created automatically.

## 2. Build and run
```
build.bat                      (or: mvn clean package -DskipTests)
run-instance.bat 8081          (window 1; start this one first so the tables are created once)
run-instance.bat 8082          (window 2)
```
Then start the gateway from `seatsurge-gateway` (`run.bat`) and open http://localhost:8080.
Check: http://localhost:8081/actuator/health and 8082 should both say `UP`.

Environment variables: `REDIS_HOST`, `REDIS_PORT`, `DB_URL`, `DB_USER`, `DB_PASSWORD`, `SESSION_SECRET` (use the same on both instances!), `ADMIN_KEY`, `INSTANCE_ID`.
Tuning (hold time, queue speed, limits) lives in `src/main/resources/application.yml`.

## 3. API (matches the frontend contract)
`POST /api/session`, `POST /api/queue/join`, `GET /api/queue/status`, `POST /api/queue/leave`, `GET /api/seats`, `GET /api/stream` (SSE),
`POST /api/holds`, `DELETE /api/holds/{id}`, `POST /api/checkout` (header `Idempotency-Key`), `POST /api/challenge/verify`,
`POST /api/telemetry`, `GET /api/dashboard`. Errors are `{error, message, ...}`: 401 session, 403 `CHALLENGE_REQUIRED` / `NOT_ADMITTED` / `BLOCKED`,
409 `SEAT_TAKEN` (with `conflict`), 410 hold expired, 429 with `retryAfter`, 502/503 payment down, 503 `REDIS_DOWN`.

## 4. How each requirement is met
| Requirement | Where |
|---|---|
| Zero double bookings | `lua/hold.lua`: group hold is all-or-nothing inside Redis (single-threaded, so atomic across instances). Database backstop: `tickets.seat_index` is a primary key. |
| Expired holds freed < 5 s | `ExpirySweeper` every 500 ms on every instance, `lua/sweep.lua` is atomic so a hold is released once. |
| Seat map p95 < 200 ms at 500 rps | `GET /seats` served from a 250 ms single-flight local cache (`SeatCache`), one Redis read per window per instance. Dashboard shows p50/p95/cache hit ratio. |
| Updates < 1 s | Lua scripts PUBLISH to `seat-events`; `SseHub` on every instance fans out to browsers; clients resync on a version gap. |
| Zero duplicate charges | Idempotency key (Redis record) + unique key in `charges` and `orders` + hold pinned while paying (`CheckoutService`). Only SUCCESS is cached; every step is safe to retry. |
| Crash after payment | `sell.lua` marks seats SOLD and writes the order to the Redis outbox in one step; `OutboxDrainer` (all instances) writes it to PostgreSQL. |
| Fair queue | `lua/queue_*.lua`: one ZSET + counter, so every instance shows the same position; admission pace is enforced inside Redis, so more instances do not speed it up. |
| Rate limiting | `lua/guard.lua`: token buckets per user AND per IP, one round trip, shared by all instances. |
| Bot screening | `BotModel`: logistic regression, 7 features, explainable reasons, rules fallback (`RuleScreening`). Trained at startup on synthetic data: F1 0.95 on held-out synthetic traffic. **That shows the pipeline works, not real-world accuracy.** Actions: ALLOW / DEPRIORITISE (pushed back 250 places) / CHALLENGE (arithmetic) / BLOCK. |
| Fail closed | Redis down: writes, queue, checkout answer 503 `REDIS_DOWN`; seat map is still served from the last snapshot (`stale: true`). Payment down: circuit breaker opens, 503, seats stay held, nobody is charged. |
| Stateless instances | Session id is an HMAC-signed token; no server-side session. Kill either instance and the other carries on. |

## 5. Test it
```
python tools/lua_test.py                       # Lua scripts on a throwaway Redis (needs redis-server on PATH)
python tools/race_test.py --base http://localhost:8080 --users 60 --reset
```
`race_test.py` checks: one seat with 60 simultaneous clicks gives exactly one winner; overlapping groups never share a seat;
8 parallel checkouts with the same key give one order and one charge; sold seats stay sold.
`seatsurge-gateway/tools/loadtest.py` drives the 500 rps seat-map load.

## 6. Demo switches (`X-Admin-Key: admin`)
```
curl -X POST localhost:8081/api/admin/config -H "X-Admin-Key: admin" -H "Content-Type: application/json" -d "{\"paymentDown\":true}"
```
Settings: `paymentDown`, `paymentFailureRate`, `paymentLatencyMs`, `botMode` (enforce | monitor | off), `botEngine` (model | rules),
`queueRequired`, `admitPerTick`, `admitMaxActive`. Applies to both instances within a second. `POST /api/admin/reset` wipes the sale (it flushes the
Redis database, so give this app its own Redis).
If a judge's own race script gets blocked as a bot, set `botMode` to `monitor`: decisions are still logged and shown on the dashboard but nothing is enforced.

## 7. Demo script for the resilience marks
1. Run both instances, open the dashboard (`/#/dashboard`): two instances UP.
2. Kill one window: traffic continues through the gateway, the dashboard marks it DOWN; SSE clients reconnect.
3. Stop Redis: the app pauses sales with a friendly message, the map stays visible; start Redis: it reseeds from PostgreSQL (sold seats are kept) and resumes.
4. `paymentDown=true`: checkout answers 503, breaker shows DOWN, seats stay held; turn it off and retry with the same key.

## 8. Known limits (say these in the design defence)
* Redis is a single node. If it loses data, sold seats are rebuilt from PostgreSQL, but holds and queue positions are lost. Production: Redis with AOF + replica/Sentinel.
* The payment provider is simulated (the `charges` table plays its idempotency ledger).
* One Redis hash `cfg` holds live settings; anyone with the admin key can change them (demo tool).
* Start instance 1 before instance 2 the very first time so the `CREATE TABLE IF NOT EXISTS` statements do not race.
