-- Seed the seat map once (idempotent, safe if several instances start together).
-- ARGV[1] = map string, one char per seat: 'A' available, 'S' sold (from the database)
-- ARGV[2] = initial version (epoch millis, so a Redis wipe never makes versions go backwards)
-- ARGV[3] = sold count
-- returns '1' if seeded, '0' if it already existed
if redis.call('EXISTS', 'seats:map') == 1 then return '0' end
redis.call('SET', 'seats:map', ARGV[1])
redis.call('SET', 'seats:ver', ARGV[2])
redis.call('SET', 'seats:sold', ARGV[3])
return '1'
