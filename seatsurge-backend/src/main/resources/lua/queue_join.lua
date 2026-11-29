-- Join the waiting room. ONE shared order for all instances: the position comes from a single
-- Redis counter, so it cannot differ between instances. Joining twice never loses your place.
-- ARGV[1]=userId  ARGV[2]=penalty (positions to push a risky session back; 0 for normal users)
-- returns JSON {status='ADMITTED'} | {status='WAITING', position, initial}
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local uid = ARGV[1]
local adm = redis.call('ZSCORE', 'queue:adm', uid)
if adm and tonumber(adm) > now then return cjson.encode({status = 'ADMITTED'}) end
local r = redis.call('ZRANK', 'queue:wait', uid)
if r then
  local init = tonumber(redis.call('HGET', 'queue:init', uid) or (r + 1))
  return cjson.encode({status = 'WAITING', position = r + 1, initial = init})
end
local seq = redis.call('INCR', 'queue:seq')
redis.call('ZADD', 'queue:wait', seq + tonumber(ARGV[2]), uid)
local pos = redis.call('ZRANK', 'queue:wait', uid) + 1
redis.call('HSET', 'queue:init', uid, pos)
return cjson.encode({status = 'WAITING', position = pos, initial = pos})
