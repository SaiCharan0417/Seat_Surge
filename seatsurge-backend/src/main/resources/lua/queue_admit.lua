-- Let the next people in, strictly in queue order. Every instance calls this on a timer; the
-- script itself enforces the global admission rate, so adding instances never speeds the queue up.
-- ARGV[1]=maxActive (cap on admitted users at once)  ARGV[2]=perTick  ARGV[3]=minIntervalMs  ARGV[4]=admitTtlMs
-- returns the number admitted, as a string
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local last = tonumber(redis.call('GET', 'queue:last') or '0')
if now - last < tonumber(ARGV[3]) then return '0' end
redis.call('SET', 'queue:last', now)
redis.call('ZREMRANGEBYSCORE', 'queue:adm', '-inf', now)
local room = tonumber(ARGV[1]) - redis.call('ZCARD', 'queue:adm')
local n = math.min(tonumber(ARGV[2]), room)
if n <= 0 then return '0' end
local popped = redis.call('ZPOPMIN', 'queue:wait', n)
local ttl = tonumber(ARGV[4])
local count = 0
for i = 1, #popped, 2 do
  local uid = popped[i]
  local seq = redis.call('INCR', 'queue:tokseq')
  local tok = redis.sha1hex(uid .. ':' .. now .. ':' .. seq)
  redis.call('SET', 'admit:' .. uid, tok, 'PX', ttl)
  redis.call('ZADD', 'queue:adm', now + ttl, uid)
  redis.call('HDEL', 'queue:init', uid)
  count = count + 1
end
return tostring(count)
