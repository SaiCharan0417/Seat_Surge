-- Expire due holds and free their seats. Safe to run on every instance at once: each run is
-- atomic, so a given expired hold is released exactly once, by whichever instance gets there first.
-- ARGV[1] = max holds to expire per run
-- returns JSON {ok=true, expired=<holds>, seats=<seats freed>, v=<version if anything changed>}
local MAP = 'seats:map'
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local due = redis.call('ZRANGEBYSCORE', 'holds:exp', '-inf', now, 'LIMIT', 0, tonumber(ARGV[1]))
local changes = {}
local freed = 0
for _, holdId in ipairs(due) do
  local pk = 'hold:' .. holdId
  if redis.call('EXISTS', pk) == 1 then
    for s in string.gmatch(redis.call('HGET', pk, 'seats'), '%d+') do
      local i = tonumber(s)
      if redis.call('GETRANGE', MAP, i, i) == 'H' then
        redis.call('SETRANGE', MAP, i, 'A')
        changes[#changes + 1] = '[' .. i .. ',"A"]'
        freed = freed + 1
      end
    end
    local uid = redis.call('HGET', pk, 'uid')
    if redis.call('GET', 'user:hold:' .. uid) == holdId then redis.call('DEL', 'user:hold:' .. uid) end
    redis.call('DEL', pk)
  end
  redis.call('ZREM', 'holds:exp', holdId)
end
local res = {ok = true, expired = #due, seats = freed}
if #changes > 0 then
  local v = redis.call('INCR', 'seats:ver')
  redis.call('PUBLISH', 'seat-events', '{"v":' .. v .. ',"changes":[' .. table.concat(changes, ',') .. ']}')
  res.v = v
end
return cjson.encode(res)
