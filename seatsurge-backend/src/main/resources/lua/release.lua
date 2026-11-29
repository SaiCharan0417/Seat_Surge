-- Voluntary release of an unpaid hold.
-- ARGV[1]=holdId  ARGV[2]=userId
-- returns JSON {ok=true} or {ok=false, err='NOT_FOUND'|'FORBIDDEN'|'ACTIVE_PAYMENT'}
local MAP = 'seats:map'
local pk = 'hold:' .. ARGV[1]
if redis.call('EXISTS', pk) == 0 then return cjson.encode({ok = false, err = 'NOT_FOUND'}) end
if redis.call('HGET', pk, 'uid') ~= ARGV[2] then return cjson.encode({ok = false, err = 'FORBIDDEN'}) end
if redis.call('HGET', pk, 'state') == 'PAYING' then return cjson.encode({ok = false, err = 'ACTIVE_PAYMENT'}) end

local changes = {}
for s in string.gmatch(redis.call('HGET', pk, 'seats'), '%d+') do
  local i = tonumber(s)
  if redis.call('GETRANGE', MAP, i, i) == 'H' then
    redis.call('SETRANGE', MAP, i, 'A')
    changes[#changes + 1] = '[' .. i .. ',"A"]'
  end
end
redis.call('DEL', pk)
redis.call('ZREM', 'holds:exp', ARGV[1])
redis.call('DEL', 'user:hold:' .. ARGV[2])
if #changes > 0 then
  local v = redis.call('INCR', 'seats:ver')
  redis.call('PUBLISH', 'seat-events', '{"v":' .. v .. ',"changes":[' .. table.concat(changes, ',') .. ']}')
end
return cjson.encode({ok = true})
