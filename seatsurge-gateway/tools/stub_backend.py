"""
Tiny stand-in for a Spring Boot instance, so the gateway can be tested before the real
backend exists. Usage:  python tools/stub_backend.py 8081
It exposes /actuator/health and a few /api endpoints that report WHICH instance answered.
"""
import asyncio
import json
import sys
import time

import uvicorn
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse, StreamingResponse

port = int(sys.argv[1]) if len(sys.argv) > 1 else 8081
NAME = f"stub-{port}"
app = FastAPI(docs_url=None, openapi_url=None)


@app.get("/actuator/health")
async def health():
    return {"status": "UP", "instance": NAME}


@app.post("/api/session")
async def session():
    return {"userId": f"u-{NAME}", "instance": NAME}


@app.get("/api/seats")
async def seats():
    return {"version": 1, "rows": 50, "cols": 100, "states": "A" * 5000, "instance": NAME}


@app.get("/api/echo")
async def echo(request: Request):
    return {"instance": NAME, "xff": request.headers.get("x-forwarded-for"), "query": dict(request.query_params)}


@app.post("/api/holds")
async def holds(request: Request):
    body = await request.json()
    return {"holdId": "h-1", "seats": body.get("seats", []), "instance": NAME}


@app.post("/api/checkout")
async def checkout(request: Request):
    return {"status": "SUCCESS", "orderId": "ORD-1", "idempotencyKey": request.headers.get("idempotency-key"), "instance": NAME}


HITS = {"slow": 0}


@app.api_route("/api/slow", methods=["GET", "POST"])
async def slow(ms: int = 1000):
    HITS["slow"] += 1  # lets tests prove a POST was NOT executed twice
    await asyncio.sleep(ms / 1000)
    return {"instance": NAME}


@app.get("/api/hits")
async def hits():
    return {"instance": NAME, **HITS}


@app.get("/api/bad")
async def bad():
    return JSONResponse({"error": "SEAT_TAKEN", "conflict": [1, 2]}, status_code=409)


@app.get("/api/stream")
async def stream():
    async def gen():
        v = 0
        yield ": connected\n\n"
        while True:
            v += 1
            payload = json.dumps({"v": v, "changes": [[v, "H"]], "instance": NAME})
            yield f"event: seat\ndata: {payload}\n\n"
            await asyncio.sleep(0.5)

    return StreamingResponse(gen(), media_type="text/event-stream", headers={"Cache-Control": "no-cache"})


if __name__ == "__main__":
    print(f"{NAME} listening on :{port} (started {time.strftime('%H:%M:%S')})")
    uvicorn.run(app, host="127.0.0.1", port=port, log_level="warning")
