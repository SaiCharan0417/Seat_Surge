-- Start of payment: pin the hold so it cannot expire under a customer who is paying.
-- The deadline is pushed out to at least now+extendMs. A hold that has already expired is refused.
-- ARGV[1]=holdId  ARGV[2]=userId  ARGV[3]=extendMs
-- returns JSON {ok=true, seats="1,2,3", exp} or {ok=false, err='NOT_FOUND'|'FORBIDDEN'|'EXPIRED'}
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local pk = 'hold:' .. ARGV[1]
if redis.call('EXISTS', pk) == 0 then return cjson.encode({ok = false, err = 'NOT_FOUND'}) end
if redis.call('HGET', pk, 'uid') ~= ARGV[2] then return cjson.encode({ok = false, err = 'FORBIDDEN'}) end
local exp = tonumber(redis.call('HGET', pk, 'exp'))
if exp < now then return cjson.encode({ok = false, err = 'EXPIRED'}) end
local newExp = math.max(exp, now + tonumber(ARGV[3]))
redis.call('HSET', pk, 'state', 'PAYING', 'exp', newExp)
redis.call('ZADD', 'holds:exp', newExp, ARGV[1])
return cjson.encode({ok = true, seats = redis.call('HGET', pk, 'seats'), exp = newExp})
