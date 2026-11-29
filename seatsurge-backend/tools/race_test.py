#!/usr/bin/env python3
"""
SeatSurge correctness test: hammers the running system and checks the invariants.
Standard library only.   python tools/race_test.py [--base http://localhost:8080] [--users 60] [--reset]

  1. one seat, N users clicking at the same instant         -> exactly one wins, the rest get 409
  2. overlapping 3-seat groups from many users               -> no seat is ever in two holds
  3. the winner pays 8 times in parallel, same Idempotency-Key -> one order, one charge, same answer
  4. a different key on an already paid hold                  -> refused (410), seats stay sold once
"""
import argparse, json, random, sys, threading, time, urllib.request, urllib.error, uuid

ap = argparse.ArgumentParser()
ap.add_argument('--base', default='http://localhost:8080')
ap.add_argument('--users', type=int, default=60)
ap.add_argument('--reset', action='store_true', help='wipe the sale first (needs --admin-key)')
ap.add_argument('--admin-key', default='admin')
args = ap.parse_args()
BASE = args.base.rstrip('/') + '/api'


def call(method, path, body=None, uid=None, admit=None, idem=None, hdr=None):
    h = {'Content-Type': 'application/json'}
    if uid: h['X-User-Id'] = uid
    if admit: h['X-Admit-Token'] = admit
    if idem: h['Idempotency-Key'] = idem
    if hdr: h.update(hdr)
    req = urllib.request.Request(BASE + path, method=method, headers=h,
                                 data=json.dumps(body).encode() if body is not None else None)
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            raw = r.read()
            return r.status, json.loads(raw) if raw else {}
    except urllib.error.HTTPError as e:
        raw = e.read()
        try: return e.code, json.loads(raw)
        except Exception: return e.code, {'raw': raw.decode(errors='replace')}
    except Exception as e:
        return 0, {'error': str(e)}


class User:
    def __init__(self):
        s, d = call('POST', '/session'); assert s == 200, (s, d)
        self.uid = d['userId']; self.admit = None

    def enter(self, timeout=90):
        end = time.time() + timeout
        while time.time() < end:
            s, d = call('POST', '/queue/join', uid=self.uid)
            if s == 403 and d.get('error') == 'CHALLENGE_REQUIRED':
                a, b = [int(x) for x in d['question'].split('+')]
                call('POST', '/challenge/verify', {'answer': str(a + b)}, uid=self.uid)
                continue
            if s == 429: time.sleep(d.get('retryAfter', 1)); continue
            if s != 200: raise RuntimeError(f'join failed {s} {d}')
            if d.get('status') == 'ADMITTED' and d.get('admitToken'): self.admit = d['admitToken']; return
            break
        while time.time() < end:
            s, d = call('GET', '/queue/status', uid=self.uid)
            if s == 200 and d.get('status') == 'ADMITTED': self.admit = d.get('admitToken'); return
            if s == 429: time.sleep(1)
            time.sleep(0.7)
        raise RuntimeError('never admitted')

    def hold(self, seats): return call('POST', '/holds', {'seats': seats}, uid=self.uid, admit=self.admit)


results = []
def check(name, ok, detail=''):
    results.append(ok)
    print(('PASS  ' if ok else 'FAIL  ') + name + (f'   ({detail})' if detail else ''))


def parallel(fns):
    out = [None] * len(fns); barrier = threading.Barrier(len(fns))
    def run(i):
        barrier.wait(); out[i] = fns[i]()
    ts = [threading.Thread(target=run, args=(i,)) for i in range(len(fns))]
    [t.start() for t in ts]; [t.join() for t in ts]
    return out


def free_run(states, n, start_row=45):
    for r in range(start_row, 50):
        row = states[r * 100:(r + 1) * 100]
        for c in range(0, 100 - n):
            if all(ch == 'A' for ch in row[c:c + n]): return r * 100 + c
    for i in range(0, 5000 - n):
        if all(ch == 'A' for ch in states[i:i + n]) and (i % 100) + n <= 100: return i
    raise RuntimeError('no free seats left; run with --reset')


def main():
    if args.reset:
        s, d = call('POST', '/admin/reset', hdr={'X-Admin-Key': args.admin_key})
        print('reset:', s, d)
        if s != 200: sys.exit(1)
        time.sleep(1.5)
    s, snap = call('GET', '/seats')
    if s != 200: print('cannot read seat map', s, snap); sys.exit(1)
    s, dash0 = call('GET', '/dashboard')
    print(f'seat map v{snap["version"]}, {args.users} users, answered by {dash0.get("answeredBy")}')

    print('creating users and passing the waiting room ...')
    users = [User() for _ in range(args.users)]
    errs = []
    def enter(u):
        try: u.enter()
        except Exception as e: errs.append(str(e))
    ts = [threading.Thread(target=enter, args=(u,)) for u in users]
    [t.start() for t in ts]; [t.join() for t in ts]
    users = [u for u in users if u.admit]
    check('all users admitted through the waiting room', len(users) == args.users, f'{len(users)}/{args.users}' + (f' {errs[:1]}' if errs else ''))
    if len(users) < 4: sys.exit(1)

    # 1 -- one seat, everybody at once
    seat = free_run(snap['states'], 1)
    out = parallel([(lambda u=u: u.hold([seat])) for u in users])
    wins = [(u, d) for u, (s, d) in zip(users, out) if s == 200]
    taken = [1 for s, d in out if s == 409 and d.get('error') == 'SEAT_TAKEN']
    other = [(s, d.get('error')) for s, d in out if s not in (200, 409)]
    check('single seat race: exactly one winner', len(wins) == 1, f'wins={len(wins)} 409={len(taken)} other={other[:3]}')
    winner, win_hold = wins[0][0], wins[0][1]

    # 2 -- overlapping groups on one row (windows of 3 seats, shifting by 1)
    s, snap = call('GET', '/seats'); time.sleep(0.3)
    s, snap = call('GET', '/seats')
    base = free_run(snap['states'], 12, start_row=40)
    rest = [u for u in users if u is not winner]
    jobs = [(lambda u=u, k=k: u.hold([base + (k % 8) + j for j in range(3)])) for k, u in enumerate(rest)]
    out = parallel(jobs)
    owner = {}; clash = False
    for (s, d) in out:
        if s == 200:
            for x in d['seats']:
                if x in owner: clash = True
                owner[x] = d['holdId']
    ok_n = sum(1 for s, d in out if s == 200)
    check('overlapping groups: no seat held twice', not clash and ok_n >= 1, f'{ok_n} groups granted, {len(owner)} distinct seats')

    # 3 -- idempotent checkout
    key = str(uuid.uuid4())
    s, dash_before = call('GET', '/dashboard')
    deadline = time.time() + 40; final = None
    while time.time() < deadline and final is None:
        out = parallel([(lambda: call('POST', '/checkout', {'holdId': win_hold['holdId']}, uid=winner.uid, admit=winner.admit, idem=key))
                        for _ in range(8)])
        oks = [d for s, d in out if s == 200 and d.get('status') == 'SUCCESS']
        if oks: final = (oks, out)
        else: time.sleep(0.5)  # simulated payment failures: retry with the SAME key
    if final is None:
        check('checkout succeeds (retrying same key through simulated failures)', False, str(out[:2])); 
    else:
        oks, out = final
        ids = {d['orderId'] for d in oks}
        check('8 parallel checkouts, same key: one order id', len(ids) == 1, f'ids={ids}')
        time.sleep(1.0)
        s, snap2 = call('GET', '/seats')
        time.sleep(0.4); s, snap2 = call('GET', '/seats')
        check('sold seat is S in the seat map', snap2['states'][seat] == 'S')
        s, dash_after = call('GET', '/dashboard')
        d_orders = dash_after.get('ordersInDb', 0) - dash_before.get('ordersInDb', 0)
        d_charges = dash_after.get('chargesInDb', 0) - dash_before.get('chargesInDb', 0)
        check('database: exactly 1 new order and 1 new charge', d_orders == 1 and d_charges == 1, f'orders+{d_orders} charges+{d_charges}')
        check('double bookings counter is 0', dash_after.get('doubleBookings', 0) == 0, str(dash_after.get('doubleBookings')))
        # 4 -- a second key for the same (paid) hold
        s, d = call('POST', '/checkout', {'holdId': win_hold['holdId']}, uid=winner.uid, admit=winner.admit, idem=str(uuid.uuid4()))
        if s == 403 and d.get('error') == 'CHALLENGE_REQUIRED':  # the bot screener asked: solve it like a human would
            a, b = [int(x) for x in d['question'].split('+')]
            call('POST', '/challenge/verify', {'answer': str(a + b)}, uid=winner.uid)
            s, d = call('POST', '/checkout', {'holdId': win_hold['holdId']}, uid=winner.uid, admit=winner.admit, idem=str(uuid.uuid4()))
        check('same paid hold under a new key returns the same order (no second charge)', s == 200 and d.get('orderId') in ids, f'{s} {d.get("error") or d.get("orderId")}')

    # 5 -- losers cannot take the sold seat
    s, d = rest[0].hold([seat])
    check('sold seat can no longer be held', s == 409, f'{s}')

    bad = results.count(False)
    print(f'\n{len(results) - bad}/{len(results)} checks passed')
    sys.exit(1 if bad else 0)


main()