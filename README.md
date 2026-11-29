# SeatSurge Gateway (FastAPI)

The single entry point of the platform. It is the "load balancer" the spec asks for.

```
Browser ──> Gateway :8080 ──┬──> Spring Boot app-1 :8081 ──┐
 (React app served here)    └──> Spring Boot app-2 :8082 ──┼──> Redis + PostgreSQL
                                                           ┘
```

**It only routes.** Locking, queueing, rate limiting and seat fan-out are built on Redis inside the Spring Boot app (the spec requires that), so every instance enforces the same shared state. The gateway never decides who gets a seat.

## Run

```bash
pip install -r requirements.txt
```

1. Build the React app: `cd ../seatsurge-frontend && npm run build` (set `VITE_USE_MOCK=false` in its `.env` first).
2. Start your two Spring Boot instances on ports 8081 and 8082.
3. Start the gateway: `./run.sh` (Linux/macOS/WSL) or `run.bat` (Windows).
4. Open **http://localhost:8080**. The React app and the API share one origin, so there is no CORS to configure.

No backend yet? `./run_stubs.sh` (or `run_stubs.bat`) starts two fake instances on 8081 and 8082 so you can try the gateway on its own.

## Settings (environment variables)

| Variable | Default | Meaning |
|---|---|---|
| `UPSTREAMS` | `http://localhost:8081,http://localhost:8082` | comma-separated backend instances (add a third to scale out) |
| `FRONTEND_DIST` | `../seatsurge-frontend/dist` (in run scripts) | folder with the built React app |
| `HEALTH_PATH` | `/actuator/health` | Spring Boot actuator health endpoint |
| `HEALTH_INTERVAL` | `2` | seconds between health checks |
| `CONNECT_TIMEOUT` | `1` | seconds to wait for a backend to accept a connection |
| `READ_TIMEOUT` | `15` | seconds to wait for a backend to answer |
| `PORT` / `WORKERS` | `8080` / `2` | gateway port and worker processes |

Your Spring Boot app needs `spring-boot-starter-actuator` so `/actuator/health` exists. Each instance must also answer unhealthy (non-2xx) when it cannot reach Redis, if you want the gateway to stop sending it traffic.

## What it guarantees

- **Round-robin** across healthy instances.
- **Failover without waiting:** a backend that refuses a connection is ejected immediately, and the request is retried on another instance. Health checks bring it back automatically after a restart.
- **Never executes a request twice.** Retry rules:
  - Connection refused or connect timeout: the request never arrived, so it is always retried elsewhere (even a POST).
  - Timeout or reset after the request was sent: it may have been processed. Retried only if it is idempotent (GET, DELETE, PUT, or a request carrying an `Idempotency-Key`, like `/api/checkout`). Any other POST gets `504` instead.
- **SSE passthrough, unbuffered:** `/api/stream` is streamed straight through. If the instance dies, the stream closes immediately and the browser's `EventSource` reconnects to a healthy instance (the React app then re-syncs the seat map).
- **Clean outage answer:** if no instance is up, `/api/**` returns `503 {"error":"NO_BACKEND", "message": ...}`, which the UI turns into a friendly "sales paused, your place is safe" notice. The React app itself is still served.
- **Forwards the real client IP** in `X-Forwarded-For` so per-IP rate limits in the backend see the user, not the gateway. Read it from that header in Spring (`server.forward-headers-strategy=framework`).

Extra endpoints: `GET /gateway/status` (per-instance up/down, requests served, errors; good for the demo) and `GET /gateway/health`. Every API response carries an `X-Served-By: app-1|app-2` header.

## Prove it works (before the judges do)

```bash
python tools/selftest.py       # 22 checks: round-robin, kill -9 failover, SSE, recovery, no double POST
python tools/loadtest.py --url http://localhost:8080/api/seats --rps 500 --seconds 10
```

`selftest.py` starts its own throwaway backends and gateway on ports 18080-18082, so it is safe to run any time.

Measured here on a 2-core sandbox, with fake backends that answer instantly and the load generator on the same machine: 500 rps for 10 s, 0 errors, p50 1.1 ms, p95 1.5 ms, even 50/50 split across instances. That shows the gateway adds about 1 ms. Your real p95 will be dominated by Spring Boot and Redis, so re-run the load test against the real backend.

## Live demo moves

| Judge action | What to do / show |
|---|---|
| "Stop an instance mid-sale" | stop app-1 (Ctrl+C or kill the process); open `/gateway/status` to show it marked down while the UI keeps working |
| "Apply heavy load" | `tools/loadtest.py`, then show the dashboard |
| "Interrupt Redis" | the backend returns 503; the UI shows the pause message and recovers on its own |

Tip: if you stop an instance with Ctrl+C, Spring Boot's graceful shutdown can keep open SSE connections alive for a while. For an instant switch-over, set `server.shutdown=immediate` or stop it with `kill -9`.
