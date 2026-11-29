"""
End-to-end self-test of the gateway. It starts its OWN stand-in backends (ports 18081/18082)
and its own gateway (port 18080), so it never clashes with your real setup.

    python tools/selftest.py

It proves: round-robin, header/query pass-through, failover when an instance is killed
(kill -9, no warning), recovery, total-outage behaviour, SSE pass-through + reconnect,
and that a non-idempotent POST is never executed twice.
"""
import http.client
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GW, A, B = 18080, 18081, 18082
procs: dict[str, subprocess.Popen] = {}
results: list[tuple[bool, str]] = []


def check(ok: bool, what: str):
    results.append((ok, what))
    print(("  PASS  " if ok else "  FAIL  ") + what)


def start_stub(port: int):
    procs[f"stub{port}"] = subprocess.Popen([sys.executable, str(ROOT / "tools/stub_backend.py"), str(port)],
                                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def kill_stub(port: int):
    p = procs.pop(f"stub{port}")
    p.kill()  # SIGKILL: an instance crash with no goodbye
    p.wait()


def call(path, method="GET", body=None, headers=None, timeout=8):
    data = json.dumps(body).encode() if body is not None else None
    h = {"Content-Type": "application/json", **(headers or {})}
    req = urllib.request.Request(f"http://127.0.0.1:{GW}{path}", data=data, method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, dict(r.headers), r.read()
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read()


def hdr(headers, name):
    for k, v in headers.items():
        if k.lower() == name.lower():
            return v
    return None


def jbody(raw):
    try:
        return json.loads(raw)
    except Exception:  # noqa: BLE001
        return {}


def wait_until(fn, secs=8):
    end = time.time() + secs
    while time.time() < end:
        if fn():
            return True
        time.sleep(0.2)
    return False


def main():
    tmp = Path(tempfile.mkdtemp())
    (tmp / "assets").mkdir()
    (tmp / "index.html").write_text("<!doctype html><title>SeatSurge</title>")
    (tmp / "assets" / "a.js").write_text("console.log(1)")

    start_stub(A)
    start_stub(B)
    env = {**os.environ,
           "UPSTREAMS": f"http://127.0.0.1:{A},http://127.0.0.1:{B}",
           "FRONTEND_DIST": str(tmp), "HEALTH_INTERVAL": "1", "READ_TIMEOUT": "1", "LOG_LEVEL": "WARNING"}
    procs["gw"] = subprocess.Popen([sys.executable, "-m", "uvicorn", "app.main:app", "--port", str(GW), "--no-access-log"],
                                   cwd=ROOT, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if not wait_until(lambda: call("/gateway/health")[0] == 200 if _alive() else False, 15):
        print("gateway did not start")
        return 2

    try:
        print("\n1. Load balancing and pass-through")
        seen = [hdr(call("/api/echo")[1], "X-Served-By") for _ in range(20)]
        check(seen.count("app-1") == 10 and seen.count("app-2") == 10, f"round-robin is even over 20 requests ({seen.count('app-1')}/{seen.count('app-2')})")
        s, h, b = call("/api/echo?a=1&b=2")
        check(jbody(b).get("query") == {"a": "1", "b": "2"}, "query string reaches the backend")
        check(bool(jbody(b).get("xff")), "X-Forwarded-For is set (needed for per-IP rate limits)")
        s, h, b = call("/api/bad")
        check(s == 409 and jbody(b).get("error") == "SEAT_TAKEN", "backend 409 + JSON body passes through unchanged")
        s, h, b = call("/api/checkout", "POST", {"holdId": "h"}, {"Idempotency-Key": "abc-123"})
        check(jbody(b).get("idempotencyKey") == "abc-123", "Idempotency-Key header is forwarded")

        print("\n2. Frontend (SPA) serving")
        check(call("/")[0] == 200 and b"SeatSurge" in call("/")[2], "index.html served at /")
        check(call("/some/deep/link")[0] == 200, "unknown route falls back to index.html (SPA)")
        check(call("/assets/a.js")[0] == 200, "static asset served")
        check(b"root:" not in call("/%2e%2e/%2e%2e/etc/passwd")[2], "path traversal does not leak files")

        print("\n3. Crash an instance mid-traffic (kill -9, no warning)")
        kill_stub(A)
        codes = [call("/api/echo")[0] for _ in range(10)]
        codes += [call("/api/holds", "POST", {"seats": [1, 2]})[0] for _ in range(10)]
        check(codes == [200] * 20, f"20/20 requests succeed right after the crash (GET and POST) -> {sum(c == 200 for c in codes)}/20")
        st = jbody(call("/gateway/status")[2])["upstreams"]
        check(st[0]["up"] is False and st[1]["up"] is True, "app-1 ejected, app-2 still up (/gateway/status)")
        check({hdr(call("/api/echo")[1], "X-Served-By") for _ in range(6)} == {"app-2"}, "all traffic now goes to app-2")

        print("\n4. SSE (live seat updates)")
        c = http.client.HTTPConnection("127.0.0.1", GW, timeout=5)
        c.request("GET", "/api/stream")
        r = c.getresponse()
        got = []
        t_end = time.time() + 3
        while time.time() < t_end and len(got) < 2:
            line = r.readline().decode()
            if line.startswith("event: seat"):
                got.append(line)
        check(r.status == 200 and len(got) >= 2, f"SSE events stream through unbuffered ({len(got)} events)")
        check(r.getheader("x-served-by") == "app-2", "stream was opened on the surviving instance")
        start_stub(A)
        check(wait_until(lambda: jbody(call("/gateway/status")[2])["upstreams"][0]["up"], 8), "restarted app-1 is brought back automatically")
        kill_stub(B)  # the instance serving our open stream dies
        t0 = time.time()
        closed = False
        try:
            while time.time() - t0 < 4:
                if r.readline() == b"":  # clean end of the chunked body
                    closed = True
                    break
        except Exception:  # noqa: BLE001
            closed = False  # a socket timeout means the gateway kept the dead stream open
        took = time.time() - t0
        check(closed and took < 3, f"open stream ends promptly when its instance dies ({took:.1f}s) so EventSource reconnects")
        c.close()
        c2 = http.client.HTTPConnection("127.0.0.1", GW, timeout=5)
        c2.request("GET", "/api/stream")
        r2 = c2.getresponse()
        check(r2.status == 200 and r2.getheader("x-served-by") == "app-1", "reconnect lands on the healthy instance")
        c2.close()

        print("\n5. Every instance down")
        kill_stub(A)
        s, h, b = call("/api/echo")
        check(s == 503 and jbody(b).get("error") == "NO_BACKEND", "clean 503 NO_BACKEND JSON (the UI shows a friendly message)")
        check(call("/")[0] == 200, "the React app itself is still served")
        start_stub(A)
        start_stub(B)
        check(wait_until(lambda: all(u["up"] for u in jbody(call("/gateway/status")[2])["upstreams"]), 10), "both instances recover automatically")

        print("\n6. No double execution (read timeout after the request was sent)")

        def hits():
            return sum(jbody(urllib.request.urlopen(f"http://127.0.0.1:{p}/api/hits").read())["slow"] for p in (A, B))

        h0 = hits()
        s, _, b = call("/api/slow?ms=3000", "POST", {})
        time.sleep(3.2)
        check(s == 504 and hits() - h0 == 1, f"POST without Idempotency-Key: 504 and executed exactly once (executions={hits() - h0})")
        h0 = hits()
        s, _, b = call("/api/slow?ms=3000", "POST", {}, {"Idempotency-Key": "k1"})
        time.sleep(3.2)
        check(s == 504 and hits() - h0 == 2, f"POST WITH Idempotency-Key: safely retried on the other instance (executions={hits() - h0})")
    finally:
        for p in procs.values():
            p.kill()

    bad = [w for ok, w in results if not ok]
    print(f"\n{len(results) - len(bad)}/{len(results)} checks passed")
    return 1 if bad else 0


def _alive():
    try:
        urllib.request.urlopen(f"http://127.0.0.1:{GW}/gateway/health", timeout=1)
        return True
    except urllib.error.HTTPError:
        return True
    except Exception:  # noqa: BLE001
        return False


if __name__ == "__main__":
    sys.exit(main())
