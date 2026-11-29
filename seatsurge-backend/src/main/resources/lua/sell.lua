-- Payment succeeded: turn the held seats into SOLD, atomically, and queue the order for the DB.
-- Fails with HOLD_GONE if the hold was swept meanwhile (caller must refund).
-- The order is written to the 'outbox:orders' list in the SAME step, so an instance crash right
-- after this call can never lose a paid order: the outbox drainer finishes the database write.
-- ARGV[1]=holdId ARGV[2]=userId ARGV[3]=orderId ARGV[4]=idempotencyKey ARGV[5]=chargeId ARGV[6]=amount
-- returns JSON {ok=true, order={...}, v} or {ok=false, err='HOLD_GONE'|'FORBIDDEN'|'BAD_STATE'|'INCONSISTENT'}
local MAP = 'seats:map'
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local pk = 'hold:' .. ARGV[1]
if redis.call('EXISTS', pk) == 0 then return cjson.encode({ok = false, err = 'HOLD_GONE'}) end
if redis.call('HGET', pk, 'uid') ~= ARGV[2] then return cjson.encode({ok = false, err = 'FORBIDDEN'}) end
if redis.call('HGET', pk, 'state') ~= 'PAYING' then return cjson.encode({ok = false, err = 'BAD_STATE'}) end

local seats = {}
for s in string.gmatch(redis.call('HGET', pk, 'seats'), '%d+') do seats[#seats + 1] = tonumber(s) end
for _, i in ipairs(seats) do
  if redis.call('GETRANGE', MAP, i, i) ~= 'H' then return cjson.encode({ok = false, err = 'INCONSISTENT'}) end
end

local changes = {}
for _, i in ipairs(seats) do
  redis.call('SETRANGE', MAP, i, 'S')
  changes[#changes + 1] = '[' .. i .. ',"S"]'
end
redis.call('INCRBY', 'seats:sold', #seats)
redis.call('DEL', pk)
redis.call('ZREM', 'holds:exp', ARGV[1])
redis.call('DEL', 'user:hold:' .. ARGV[2])

local order = {orderId = ARGV[3], userId = ARGV[2], holdId = ARGV[1], seats = seats,
               amount = tonumber(ARGV[6]), chargeId = ARGV[5], idemKey = ARGV[4], ts = now}
local json = cjson.encode(order)
redis.call('RPUSH', 'outbox:orders', json)
redis.call('SET', 'sold:hold:' .. ARGV[1], json, 'EX', 86400)

local v = redis.call('INCR', 'seats:ver')
redis.call('PUBLISH', 'seat-events', '{"v":' .. v .. ',"changes":[' .. table.concat(changes, ',') .. ']}')
return cjson.encode({ok = true, order = order, raw = json, v = v})
