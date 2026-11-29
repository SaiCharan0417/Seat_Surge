-- Atomic read of (version, seat map) so a snapshot can never pair a map with the wrong version.
-- returns '' if the map is not seeded, else "<version>:<5000-char map>"
local m = redis.call('GET', 'seats:map')
if not m then return '' end
local v = redis.call('GET', 'seats:ver') or '0'
return v .. ':' .. m
