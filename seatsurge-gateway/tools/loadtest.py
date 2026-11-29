"""
Simple open-loop load generator for the demo: fires GET requests at a fixed rate
through the gateway and reports p50/p95/p99 latency, errors and the split per instance.

  python tools/loadtest.py --url http://localhost:8080/api/seats --rps 500 --seconds 10

Tip: run it on a different machine/terminal than the gateway if you can; on one laptop the
load generator competes with the gateway and both Spring Boot instances for CPU.
"""
import argparse
import asyncio
import collections
import statistics
import time

import aiohttp


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default="http://localhost:8080/api/seats")
    ap.add_argument("--rps", type=int, default=500)
    ap.add_argument("--seconds", type=int, default=10)
    a = ap.parse_args()

    lat, errs, by = [], collections.Counter(), collections.Counter()
    conn = aiohttp.TCPConnector(limit=0)
    async with aiohttp.ClientSession(connector=conn, timeout=aiohttp.ClientTimeout(total=10),
                                     cookie_jar=aiohttp.DummyCookieJar()) as s:
        async def one():
            t = time.perf_counter()
            try:
                async with s.get(a.url) as r:
                    await r.read()
                    lat.append((time.perf_counter() - t) * 1000)
                    by[r.headers.get("x-served-by", "?")] += 1
                    if r.status >= 400:
                        errs[r.status] += 1
            except Exception as e:  # noqa: BLE001
                errs[type(e).__name__] += 1

        tasks = []
        start = time.perf_counter()
        total = a.rps * a.seconds
        for i in range(total):
            tasks.append(asyncio.create_task(one()))
            delay = start + (i + 1) / a.rps - time.perf_counter()
            if delay > 0:
                await asyncio.sleep(delay)
        await asyncio.gather(*tasks)
        elapsed = time.perf_counter() - start

    lat.sort()
    q = lambda p: lat[min(len(lat) - 1, int(len(lat) * p))] if lat else float("nan")  # noqa: E731
    print(f"sent {total} in {elapsed:.1f}s  ({total / elapsed:.0f} rps)")
    print(f"ok={len(lat) - sum(errs.values())}  errors={dict(errs) or 0}")
    print(f"latency ms  p50={q(.50):.1f}  p95={q(.95):.1f}  p99={q(.99):.1f}  mean={statistics.mean(lat) if lat else 0:.1f}")
    print(f"served by   {dict(by)}")
    print("TARGET p95 < 200 ms:", "PASS" if q(.95) < 200 else "FAIL")


asyncio.run(main())
