-- ATOMIC GROUP HOLD: all requested seats or none. Runs as one uninterruptible step inside
-- Redis, so two instances (or 500 clicks) can never both get the same seat.
--
-- ARGV[1]=holdId  ARGV[2]=userId  ARGV[3]=ttlMs  ARGV[4]=graceMs  ARGV[5..]=seat indexes (1..6)
-- returns JSON: {ok=true, holdId, exp, now, seats, v}
--            or {ok=false, err='SEAT_TAKEN', conflict=[...]} | 'NOT_SEEDED' | 'ACTIVE_PAYMENT' | 'BAD_COUNT'
local MAP = 'seats:map'
if redis.call('EXISTS', MAP) == 0 then return cjson.encode({ok = false, err = 'NOT_SEEDED'}) end

local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local holdId, uid = ARGV[1], ARGV[2]
local ttl, grace = tonumber(ARGV[3]), tonumber(ARGV[4])
local n = #ARGV - 4
if n < 1 or n > 6 then return cjson.encode({ok = false, err = 'BAD_COUNT'}) end

local changes = {}
local function add(i, s) changes[#changes + 1] = '[' .. i .. ',"' .. s .. '"]' end
-- one version bump + one pub/sub message per script run, published INSIDE the script so
-- the event order always matches the order of state changes
local function finish(res)
  if #changes > 0 then
    local v = redis.call('INCR', 'seats:ver')
    redis.call('PUBLISH', 'seat-events', '{"v":' .. v .. ',"changes":[' .. table.concat(changes, ',') .. ']}')
    res.v = v
  end
  return cjson.encode(res)
end

-- one active hold per user: a new hold replaces an older unpaid one
local prev = redis.call('GET', 'user:hold:' .. uid)
if prev then
  local pk = 'hold:' .. prev
  local st = redis.call('HGET', pk, 'state')
  if st == 'PAYING' then return cjson.encode({ok = false, err = 'ACTIVE_PAYMENT'}) end
  if st == 'HELD' then
    for s in string.gmatch(redis.call('HGET', pk, 'seats'), '%d+') do
      local i = tonumber(s)
      if redis.call('GETRANGE', MAP, i, i) == 'H' then
        redis.call('SETRANGE', MAP, i, 'A')
        add(i, 'A')
      end
    end
    redis.call('DEL', pk)
    redis.call('ZREM', 'holds:exp', prev)
  end
  redis.call('DEL', 'user:hold:' .. uid)
end

-- check every seat first ...
local conflict = {}
for k = 1, n do
  local i = tonumber(ARGV[4 + k])
  if redis.call('GETRANGE', MAP, i, i) ~= 'A' then conflict[#conflict + 1] = i end
end
if #conflict > 0 then return finish({ok = false, err = 'SEAT_TAKEN', conflict = conflict}) end

-- ... then take them all
local exp = now + ttl
local seatList = {}
for k = 1, n do
  local i = tonumber(ARGV[4 + k])
  redis.call('SETRANGE', MAP, i, 'H')
  add(i, 'H')
  seatList[#seatList + 1] = i
end
redis.call('HSET', 'hold:' .. holdId, 'uid', uid, 'seats', table.concat(seatList, ','), 'exp', exp, 'state', 'HELD')
redis.call('PEXPIRE', 'hold:' .. holdId, ttl + grace)
redis.call('ZADD', 'holds:exp', exp, holdId)
redis.call('SET', 'user:hold:' .. uid, holdId, 'PX', ttl + grace)
return finish({ok = true, holdId = holdId, exp = exp, now = now, seats = seatList})
