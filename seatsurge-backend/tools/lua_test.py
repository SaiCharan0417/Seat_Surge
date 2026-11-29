"""
Proves the Redis scripts (the heart of SeatSurge) against a REAL Redis, under concurrency.
Many threads with their own connections stand in for many app instances.

    pip install redis
    python tools/lua_test.py              # starts its own throwaway redis-server on port 6390
    python tools/lua_test.py --port 6379 --no-spawn   # or use a Redis you already run (it WIPES db 15)

Checks: zero double-holds under races, all-or-nothing group holds, expiry + release events,
payment pinning, no sale after expiry, fair shared queue, rate limits shared across "instances".
"""
import argparse
import json
import random
import shutil
import subprocess
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import redis

LUA = Path(__file__).resolve().parent.parent / "src/main/resources/lua"
N_SEATS = 5000
results = []


def check(ok, what):
    results.append(ok)
    print(("  PASS  " if ok else "  FAIL  ") + what)


class Env:
    def __init__(self, port):
        self.pool = redis.ConnectionPool(host="127.0.0.1", port=port, db=15, decode_responses=True, max_connections=400)
        self.r = redis.Redis(connection_pool=self.pool)
        self.src = {p.stem: p.read_text() for p in LUA.glob("*.lua")}

    def run(self, name, *args):
        return self.r.eval(self.src[name], 0, *[str(a) for a in args])

    def j(self, name, *args):
        return json.loads(self.run(name, *args))

    def reset(self, sold=()):
        self.r.flushdb()
        m = ["A"] * N_SEATS
        for i in sold:
            m[i] = "S"
        self.run("seed", "".join(m), int(time.time() * 1000), len(sold))

    def hold(self, hid, uid, seats, ttl=120000):
        return self.j("hold", hid, uid, ttl, 3600000, *seats)

    def state(self, i):
        return self.r.getrange("seats:map", i, i)


class Events:
    """Collects every pub/sub event, like an app instance's SSE hub does."""
    def __init__(self, env):
        self.ps = env.r.pubsub()
        self.ps.subscribe("seat-events")
        self.ps.get_message(timeout=1)
        self.msgs = []
        self.stop = False
        self.t = threading.Thread(target=self.loop, daemon=True)
        self.t.start()

    def loop(self):
        while not self.stop:
            m = self.ps.get_message(timeout=0.05)
            if m and m["type"] == "message":
                self.msgs.append((time.time(), json.loads(m["data"])))

    def close(self):
        self.stop = True
        self.t.join()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=6390)
    ap.add_argument("--no-spawn", action="store_true")
    a = ap.parse_args()
    proc = None
    if not a.no_spawn:
        exe = shutil.which("redis-server")
        if not exe:
            print("redis-server not found; start Redis yourself and use --no-spawn --port 6379")
            return 2
        proc = subprocess.Popen([exe, "--port", str(a.port), "--save", "", "--appendonly", "no"],
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        time.sleep(0.8)
    env = Env(a.port)
    try:
        env.r.ping()
    except Exception as e:  # noqa: BLE001
        print("cannot reach redis:", e)
        return 2

    try:
        print("\n1. Race for ONE seat: 300 users, 300 threads, same instant")
        env.reset()
        ev = Events(env)
        bar = threading.Barrier(300)

        def one(k):
            bar.wait()
            return env.hold(f"h{k}", f"u{k}", [100])

        with ThreadPoolExecutor(300) as ex:
            res = list(ex.map(one, range(300)))
        wins = [x for x in res if x["ok"]]
        check(len(wins) == 1, f"exactly one winner ({len(wins)})")
        check(all(x["err"] == "SEAT_TAKEN" for x in res if not x["ok"]), "all 299 others told SEAT_TAKEN")
        check(env.state(100) == "H", "seat is held in the map")
        time.sleep(0.2)
        ev.close()
        vs = [m["v"] for _, m in ev.msgs]
        check(len(vs) == 1, f"only the winning change was broadcast ({len(vs)} event)")

        print("\n2. Overlapping GROUP bookings (3 groups that all overlap), 150 threads")
        env.reset()
        groups = [list(range(200, 206)), list(range(203, 209)), list(range(205, 211))]
        bar = threading.Barrier(150)

        def grp(k):
            bar.wait()
            return k % 3, env.hold(f"h{k}", f"u{k}", groups[k % 3])

        with ThreadPoolExecutor(150) as ex:
            res = list(ex.map(grp, range(150)))
        wins = [(g, x) for g, x in res if x["ok"]]
        held = [i for i in range(195, 215) if env.state(i) == "H"]
        check(len(wins) == 1, f"only one overlapping group wins ({len(wins)})")
        check(len(held) == 6, f"all-or-nothing: exactly 6 seats held, no partial group ({len(held)})")

        print("\n3. Chaos: 600 threads grab random groups from a small pool; check the invariant")
        env.reset()
        ev = Events(env)
        random.seed(7)
        reqs = []
        for k in range(600):
            size = random.randint(1, 6)
            start = random.randint(0, 120 - size)
            reqs.append((k, list(range(start, start + size))))
        bar = threading.Barrier(100)

        def chaos(item):
            k, seats = item
            if k < 100:
                bar.wait()
            return env.hold(f"h{k}", f"u{k}", seats)

        with ThreadPoolExecutor(100) as ex:
            res = list(ex.map(chaos, reqs))
        winners = [x for x in res if x["ok"]]
        seen = {}
        dup = 0
        for w in winners:
            for s in w["seats"]:
                if s in seen:
                    dup += 1
                seen[s] = w["holdId"]
        h_in_map = {i for i in range(N_SEATS) if env.state(i) == "H"}
        check(dup == 0, f"no seat given to two holds ({len(winners)} holds, {len(seen)} seats, {dup} duplicates)")
        check(h_in_map == set(seen), "seats marked H in Redis are exactly the seats of the winning holds")
        time.sleep(0.2)
        ev.close()
        vs = sorted(m["v"] for _, m in ev.msgs)
        check(vs == list(range(vs[0], vs[0] + len(vs))), f"event versions are consecutive, so clients can detect gaps ({len(vs)} events)")

        print("\n4. Expiry: holds expire and everyone sees the seats come back")
        env.reset()
        ev = Events(env)
        ttl = 600
        env.hold("hx", "ux", [10, 11, 12], ttl=ttl)
        t_exp = time.time() + ttl / 1000
        released_at = None
        while time.time() < t_exp + 3:
            r = env.j("sweep", 100)
            if r["expired"]:
                released_at = time.time()
                break
            time.sleep(0.1)  # the app sweeps every 500 ms; 100 ms here keeps the test quick
        check(released_at is not None and released_at - t_exp < 5, f"hold swept {0 if not released_at else released_at - t_exp:.2f}s after expiry (target < 5 s)")
        check(all(env.state(i) == "A" for i in (10, 11, 12)), "seats are available again")
        time.sleep(0.2)
        ev.close()
        check(any(["A"] == [c[1] for c in m["changes"][:1]] for _, m in ev.msgs), "a release event was broadcast")

        print("\n5. Pay flow: pin -> sell -> outbox")
        env.reset()
        env.hold("hp", "up", [20, 21])
        pin = env.j("pin", "hp", "up", 60000)
        check(pin["ok"] and pin["seats"] == "20,21", "pin ok")
        s1 = env.j("sell", "hp", "up", "ORD-1", "idem-1", "ch-1", 5000)
        check(s1["ok"] and env.state(20) == "S" and env.state(21) == "S", "sold: seats are S")
        check(env.r.llen("outbox:orders") == 1 and env.r.get("sold:hold:hp") is not None, "order is in the outbox (crash-safe) and replayable by hold id")
        check(int(env.r.get("seats:sold")) == 2, "sold counter updated")
        s2 = env.j("sell", "hp", "up", "ORD-2", "idem-1", "ch-1", 5000)
        check((not s2["ok"]) and s2["err"] == "HOLD_GONE", "selling the same hold twice is refused")
        env.j("sweep", 100)
        check(env.state(20) == "S", "sweeper never frees sold seats")

        print("\n6. A hold that already expired cannot be paid for")
        env.reset()
        env.hold("he", "ue", [30], ttl=200)
        time.sleep(0.4)
        pin = env.j("pin", "he", "ue", 60000)
        check((not pin["ok"]) and pin["err"] == "EXPIRED", "pin refused after expiry")
        env.j("sweep", 100)
        s = env.j("sell", "he", "ue", "ORD-9", "k", "c", 100)
        check((not s["ok"]) and s["err"] == "HOLD_GONE" and env.state(30) == "A", "no sale after expiry; seat is free for others")

        print("\n7. Payment in progress keeps the hold alive past its original deadline")
        env.reset()
        env.hold("hk", "uk", [40], ttl=300)
        env.j("pin", "hk", "uk", 5000)
        time.sleep(0.6)
        r = env.j("sweep", 100)
        check(r["expired"] == 0 and env.state(40) == "H", "pinned hold survives the sweep")
        check(env.j("sell", "hk", "uk", "ORD-5", "k5", "c5", 100)["ok"], "and the payment can still complete")

        print("\n8. Ownership + replacement")
        env.reset()
        env.hold("ha", "ua", [50])
        check(env.j("release", "ha", "intruder")["err"] == "FORBIDDEN", "another user cannot release my hold")
        env.hold("hb", "ua", [51])
        check(env.state(50) == "A" and env.state(51) == "H", "new hold replaces my old unpaid hold")
        check(env.j("release", "hb", "ua")["ok"] and env.state(51) == "A", "owner can release")

        print("\n9. Waiting room: one shared fair order")
        env.reset()
        bar = threading.Barrier(200)

        def join(k):
            bar.wait()
            return env.j("queue_join", f"q{k}", 0)

        with ThreadPoolExecutor(200) as ex:
            res = list(ex.map(join, range(200)))
        pos = sorted(x["position"] for x in res)
        check(pos == list(range(1, 201)), "200 simultaneous joins get positions 1..200, no duplicates, no gaps")
        again = env.j("queue_join", "q5", 0)
        first = [x for x in res][5]
        check(again["position"] == first["position"], "joining twice keeps your original place")
        env.j("queue_join", "slowbot", 50)  # risky session: pushed back by 50 positions
        for k in range(60):
            env.j("queue_join", f"later{k}", 0)
        sb = env.j("queue_status", "slowbot")["position"]
        check(sb == 251, f"risky session is pushed back ~50 places behind later arrivals (position {sb}, would have been 201)")
        n = env.run("queue_admit", 1000, 10, 0, 600000)
        check(int(n) == 10, "admit lets exactly 10 in")
        admitted = sorted(env.r.zrange("queue:adm", 0, -1))
        expected_first10 = [u for u, _ in sorted(((f"q{k}", res[k]["position"]) for k in range(200)), key=lambda x: x[1])][:10]
        check(set(admitted) == set(expected_first10), "the 10 admitted are exactly the 10 who joined first")
        st = env.j("queue_status", expected_first10[0])
        check(st["status"] == "ADMITTED" and len(st["token"]) == 40, "admitted user gets a token")
        env.run("queue_admit", 1000, 10, 100000, 600000)
        check(int(env.run("queue_admit", 1000, 10, 60000, 600000)) == 0, "global admission rate limit holds even if several instances call it")
        env.run("queue_leave", "q150")
        check(env.j("queue_status", "q150")["status"] == "NOT_IN_QUEUE", "leaving removes you")

        print("\n10. Rate limiting shared across instances")
        env.reset()
        bar = threading.Barrier(100)

        def hit(k):
            bar.wait()
            return env.run("guard", "same-user", "1.1.1.1", "WRITE", 20, 0.0001, 1000, 1000)

        with ThreadPoolExecutor(100) as ex:
            res = list(ex.map(hit, range(100)))
        ok = sum(1 for x in res if x.startswith("1:"))
        check(ok == 20, f"per-user limit: exactly 20 of 100 simultaneous requests allowed ({ok})")
        env.reset()
        bar = threading.Barrier(100)

        def hit2(k):
            bar.wait()
            return env.run("guard", f"user{k % 10}", "9.9.9.9", "WRITE", 1000, 1000, 30, 0.0001)

        with ThreadPoolExecutor(100) as ex:
            res = list(ex.map(hit2, range(100)))
        ok = sum(1 for x in res if x.startswith("1:"))
        check(ok == 30, f"per-IP limit: exactly 30 of 100 requests from one IP allowed ({ok})")
        check(env.r.scard("bot:ip:9.9.9.9") == 10, "bot signal: 10 distinct users recorded behind that IP")
        print("   example denial:", [x for x in res if x.startswith("0:")][0])
    finally:
        if proc:
            proc.terminate()
    bad = results.count(False)
    print(f"\n{len(results) - bad}/{len(results)} checks passed")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
