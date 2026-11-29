-- Per-user AND per-IP token-bucket rate limit, shared by every instance, in ONE Redis round trip.
-- Also feeds the bot screener: writes-per-minute per user and distinct users per IP.
-- ARGV[1]=userId ('-' if none)  ARGV[2]=ip  ARGV[3]=class (READ|WRITE|POLL|SESSION)
-- ARGV[4]=userCapacity ARGV[5]=userRefillPerSec ARGV[6]=ipCapacity ARGV[7]=ipRefillPerSec
-- returns "ok:retryAfterSec:writesPerMin:ipUsers"   (ok is 1 or 0)
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local uid, ip, class = ARGV[1], ARGV[2], ARGV[3]

local function bucket(key, cap, refill)
  local d = redis.call('HMGET', key, 'tok', 'ts')
  local tok, ts = tonumber(d[1]), tonumber(d[2])
  if not tok then tok = cap; ts = now end
  tok = math.min(cap, tok + (now - ts) / 1000 * refill)
  local ok, retry = 1, 0
  if tok >= 1 then
    tok = tok - 1
  else
    ok = 0
    retry = math.ceil((1 - tok) / refill)
  end
  redis.call('HSET', key, 'tok', tok, 'ts', now)
  redis.call('PEXPIRE', key, math.ceil(cap / refill * 1000) + 2000)
  return ok, retry
end

local ok, retry = 1, 0
if uid ~= '-' then
  local o, r = bucket('rl:u:' .. class .. ':' .. uid, tonumber(ARGV[4]), tonumber(ARGV[5]))
  if o == 0 then ok = 0; if r > retry then retry = r end end
end
local o2, r2 = bucket('rl:ip:' .. class .. ':' .. ip, tonumber(ARGV[6]), tonumber(ARGV[7]))
if o2 == 0 then ok = 0; if r2 > retry then retry = r2 end end

local writes, ipUsers = 0, 0
if uid ~= '-' then
  if class == 'WRITE' then
    writes = redis.call('INCR', 'bot:w:' .. uid)
    if writes == 1 then redis.call('EXPIRE', 'bot:w:' .. uid, 60) end
  else
    writes = tonumber(redis.call('GET', 'bot:w:' .. uid) or '0')
  end
  redis.call('SADD', 'bot:ip:' .. ip, uid)
  redis.call('EXPIRE', 'bot:ip:' .. ip, 120)
  ipUsers = redis.call('SCARD', 'bot:ip:' .. ip)
end
return string.format('%d:%d:%d:%d', ok, retry, writes, ipUsers)
