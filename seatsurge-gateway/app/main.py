"""
SeatSurge gateway: the single entry point in front of 2+ stateless Spring Boot instances.

  Browser --> this gateway (:8080) --+--> Spring Boot app-1 (:8081)
                                     +--> Spring Boot app-2 (:8082)

What it does (and deliberately ONLY this):
  * serves the built React app (dist/)
  * round-robin load balancing of /api/** across healthy instances
  * active health checks + passive ejection (an instance that refuses connections is
    skipped immediately, no need to wait for the next health check)
  * safe retries on another instance (see RETRY RULES below)
  * unbuffered pass-through of the SSE stream (/api/stream)
  * /gateway/status so you can show the judges which instance served what

Rate limiting, queueing, locking and fan-out are NOT here: the spec wants them built
on Redis inside the backend, so every instance enforces the same shared limits.

RETRY RULES (why no request is ever executed twice):
  * connection refused / connect timeout -> the request never reached the instance,
    so it is always safe to retry on another one (even a POST).
  * read timeout / connection reset after sending -> the instance MAY have processed
    it. Retry only if the request is idempotent: GET/HEAD/OPTIONS/DELETE/PUT, or any
    request that carries an Idempotency-Key header. Otherwise answer 504.
  * 502/504 from an instance -> same rule as above.
"""
import asyncio
import itertools
import logging
import os
import time
from contextlib import asynccontextmanager
from pathlib import Path

import aiohttp
from fastapi import FastAPI, Request, Response
from fastapi.responses import FileResponse, JSONResponse, StreamingResponse
from fastapi.staticfiles import StaticFiles

log = logging.getLogger("gateway")
logging.basicConfig(level=os.getenv("LOG_LEVEL", "INFO"), format="%(asctime)s %(levelname)s %(message)s")

# ------------------------------------------------------------------ config
UPSTREAMS = [
    u.strip().rstrip("/")
    for u in os.getenv("UPSTREAMS", "http://localhost:8081,http://localhost:8082").split(",")
    if u.strip()
]
HEALTH_PATH = os.getenv("HEALTH_PATH", "/actuator/health")  # Spring Boot actuator
HEALTH_INTERVAL = float(os.getenv("HEALTH_INTERVAL", "2"))  # seconds
HEALTH_TIMEOUT = float(os.getenv("HEALTH_TIMEOUT", "1.0"))
CONNECT_TIMEOUT = float(os.getenv("CONNECT_TIMEOUT", "1.0"))
READ_TIMEOUT = float(os.getenv("READ_TIMEOUT", "15"))
FRONTEND_DIST = Path(os.getenv("FRONTEND_DIST", "./dist")).resolve()

HOP_BY_HOP = {
    "connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "te",
    "trailers", "transfer-encoding", "upgrade", "host", "content-length",
}
SKIP_RESPONSE = HOP_BY_HOP | {"content-encoding"}
SAFE_METHODS = {"GET", "HEAD", "OPTIONS", "DELETE", "PUT"}

# Failures that mean "the request never reached the instance" -> always safe to retry.
CONNECT_ERRORS = (aiohttp.ClientConnectorError, aiohttp.ConnectionTimeoutError)
# Failures after the request was (possibly) sent -> retry only if idempotent.
SENT_ERRORS = (
    aiohttp.ServerTimeoutError, aiohttp.ServerDisconnectedError, aiohttp.ClientOSError,
    aiohttp.ClientPayloadError, asyncio.TimeoutError,
)


# ------------------------------------------------------------------ upstream pool
class Upstream:
    def __init__(self, url: str, idx: int):
        self.url = url
        self.name = f"app-{idx + 1}"
        self.up = True
        self.reason = "starting"
        self.inflight = 0
        self.served = 0
        self.errors = 0
        self.last_check = 0.0

    def mark_down(self, reason: str):
        if self.up:
            log.warning("%s (%s) marked DOWN: %s", self.name, self.url, reason)
        self.up = False
        self.reason = reason

    def mark_up(self):
        if not self.up:
            log.info("%s (%s) is back UP", self.name, self.url)
        self.up = True
        self.reason = "ok"


pool = [Upstream(u, i) for i, u in enumerate(UPSTREAMS)]
_rr = itertools.count()
session: aiohttp.ClientSession | None = None


def pick(exclude: set[str]) -> Upstream | None:
    """Round-robin over healthy instances not yet tried for this request."""
    candidates = [u for u in pool if u.up and u.name not in exclude]
    if not candidates:
        return None
    return candidates[next(_rr) % len(candidates)]


async def check_one(u: Upstream):
    try:
        async with session.get(u.url + HEALTH_PATH, timeout=aiohttp.ClientTimeout(total=HEALTH_TIMEOUT)) as r:
            await r.read()
            if 200 <= r.status < 300:
                u.mark_up()
            else:
                u.mark_down(f"health returned {r.status}")
    except Exception as e:  # noqa: BLE001
        u.mark_down(type(e).__name__)
    u.last_check = time.time()


async def health_loop():
    while True:
        await asyncio.gather(*(check_one(u) for u in pool))
        await asyncio.sleep(HEALTH_INTERVAL)


@asynccontextmanager
async def lifespan(_: FastAPI):
    global session
    session = aiohttp.ClientSession(
        connector=aiohttp.TCPConnector(limit=0, keepalive_timeout=15, ttl_dns_cache=300),  # limit=0: no cap
        timeout=aiohttp.ClientTimeout(total=None, connect=CONNECT_TIMEOUT, sock_read=READ_TIMEOUT),
        cookie_jar=aiohttp.DummyCookieJar(),  # the gateway must never store cookies
        auto_decompress=False,
        skip_auto_headers=("User-Agent",),
    )
    await asyncio.gather(*(check_one(u) for u in pool))  # know who is alive before the first request
    task = asyncio.create_task(health_loop())
    log.info("gateway up; upstreams=%s dist=%s (exists=%s)", UPSTREAMS, FRONTEND_DIST, FRONTEND_DIST.exists())
    yield
    task.cancel()
    await session.close()


app = FastAPI(title="SeatSurge Gateway", lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)


# ------------------------------------------------------------------ helpers
def forward_headers(request: Request) -> dict:
    h = {k: v for k, v in request.headers.items() if k.lower() not in HOP_BY_HOP}
    h["accept-encoding"] = "identity"  # no gzip round-trip between gateway and app
    client_ip = request.client.host if request.client else ""
    prior = request.headers.get("x-forwarded-for")
    h["x-forwarded-for"] = f"{prior}, {client_ip}" if prior else client_ip  # per-IP rate limits need this
    h["x-forwarded-proto"] = request.url.scheme
    h["x-forwarded-host"] = request.headers.get("host", "")
    return h


def target_url(u: Upstream, request: Request, path: str) -> str:
    q = request.url.query
    return f"{u.url}/api/{path}" + (f"?{q}" if q else "")


def err(status: int, code: str, message: str, **extra) -> JSONResponse:
    return JSONResponse({"error": code, "message": message, **extra}, status_code=status)


# ------------------------------------------------------------------ SSE pass-through
@app.get("/api/stream")
async def stream(request: Request):
    """Pass the SSE stream through unbuffered. If the instance dies mid-stream the
    connection just ends and the browser's EventSource reconnects, landing on a healthy
    instance. The frontend then re-syncs the full seat map."""
    headers = forward_headers(request)
    headers["accept"] = "text/event-stream"
    tried: set[str] = set()
    while True:
        u = pick(tried)
        if u is None:
            return err(503, "NO_BACKEND", "Sales are briefly paused while we recover. Your place and holds are safe.")
        tried.add(u.name)
        try:
            upstream = await session.get(
                target_url(u, request, "stream"), headers=headers,
                timeout=aiohttp.ClientTimeout(total=None, connect=CONNECT_TIMEOUT, sock_read=None),
            )
        except CONNECT_ERRORS as e:
            u.mark_down(type(e).__name__)
            continue
        except SENT_ERRORS as e:
            u.mark_down(type(e).__name__)
            continue
        break

    if upstream.status != 200:
        body = await upstream.read()
        status = upstream.status
        ctype = upstream.headers.get("content-type", "application/json")
        upstream.release()
        return Response(body, status_code=status, media_type=ctype)

    u.inflight += 1
    u.served += 1

    async def gen():
        try:
            async for chunk in upstream.content.iter_any():
                yield chunk
        except SENT_ERRORS:
            pass  # instance went away; the browser will reconnect
        finally:
            u.inflight -= 1
            upstream.close()

    return StreamingResponse(
        gen(),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no", "X-Served-By": u.name},
    )


# ------------------------------------------------------------------ normal API proxy
@app.api_route("/api/{path:path}", methods=["GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS", "HEAD"])
async def proxy(path: str, request: Request):
    body = await request.body()
    headers = forward_headers(request)
    method = request.method
    may_retry_after_send = method in SAFE_METHODS or "idempotency-key" in {k.lower() for k in headers}

    tried: set[str] = set()
    last_problem = "no healthy instance"
    maybe_processed = False  # true once any instance may have seen the request
    while True:
        u = pick(tried)
        if u is None:
            break
        tried.add(u.name)
        u.inflight += 1
        try:
            async with session.request(method, target_url(u, request, path), headers=headers,
                                       data=body or None, allow_redirects=False) as r:
                content = await r.read()
                status = r.status
                resp_headers = r.headers
        except CONNECT_ERRORS as e:
            # never reached the instance: safe to retry anywhere
            u.errors += 1
            u.mark_down(type(e).__name__)
            last_problem = type(e).__name__
            continue
        except SENT_ERRORS as e:
            u.errors += 1
            last_problem = type(e).__name__
            maybe_processed = True
            if may_retry_after_send:
                continue
            break
        finally:
            u.inflight -= 1

        if status in (502, 504) and may_retry_after_send and len(tried) < len(pool):
            u.errors += 1
            last_problem = f"upstream {status}"
            maybe_processed = True
            continue

        u.served += 1
        out = Response(content=content, status_code=status)
        for k, v in resp_headers.items():  # .items() keeps repeated headers such as Set-Cookie
            if k.lower() not in SKIP_RESPONSE:
                out.headers.append(k, v)
        out.headers["X-Served-By"] = u.name
        return out

    if maybe_processed:
        return err(504, "UPSTREAM_TIMEOUT",
                   "The server did not answer in time. Your action may or may not have gone through; please check and retry.",
                   detail=last_problem)
    return err(503, "NO_BACKEND",
               "Sales are briefly paused while we recover. Your place and holds are safe.",
               detail=last_problem)


# ------------------------------------------------------------------ gateway introspection
@app.get("/gateway/status")
async def status():
    return {
        "healthCheck": {"path": HEALTH_PATH, "intervalSeconds": HEALTH_INTERVAL},
        "upstreams": [
            {"name": u.name, "url": u.url, "up": u.up, "reason": u.reason,
             "inflight": u.inflight, "served": u.served, "errors": u.errors,
             "lastCheckAgoSeconds": round(time.time() - u.last_check, 1) if u.last_check else None}
            for u in pool
        ],
    }


@app.get("/gateway/health")
async def health():
    ok = any(u.up for u in pool)
    return JSONResponse({"status": "UP" if ok else "DOWN"}, status_code=200 if ok else 503)


# ------------------------------------------------------------------ React app (SPA)
if (FRONTEND_DIST / "assets").exists():
    app.mount("/assets", StaticFiles(directory=FRONTEND_DIST / "assets"), name="assets")


@app.get("/{full_path:path}", include_in_schema=False)
async def spa(full_path: str):
    index = FRONTEND_DIST / "index.html"
    if not index.exists():
        return JSONResponse(
            {"message": "Frontend not found. Build it (npm run build) and set FRONTEND_DIST to its dist folder.",
             "expected": str(FRONTEND_DIST)}, status_code=404)
    candidate = (FRONTEND_DIST / full_path).resolve()
    if full_path and candidate.is_file() and FRONTEND_DIST in candidate.parents:
        return FileResponse(candidate)
    return FileResponse(index)
