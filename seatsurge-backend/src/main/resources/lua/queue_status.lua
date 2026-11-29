-- Where am I in the waiting room?
-- ARGV[1]=userId
-- returns JSON {status='ADMITTED', token} | {status='WAITING', position, initial} | {status='NOT_IN_QUEUE'}
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local uid = ARGV[1]
local adm = redis.call('ZSCORE', 'queue:adm', uid)
if adm and tonumber(adm) > now then
  local tok = redis.call('GET', 'admit:' .. uid)
  if tok then return cjson.encode({status = 'ADMITTED', token = tok}) end
end
local r = redis.call('ZRANK', 'queue:wait', uid)
if r then
  local init = tonumber(redis.call('HGET', 'queue:init', uid) or (r + 1))
  return cjson.encode({status = 'WAITING', position = r + 1, initial = init})
end
return cjson.encode({status = 'NOT_IN_QUEUE'})
