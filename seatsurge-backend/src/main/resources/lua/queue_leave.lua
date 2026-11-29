-- Leave the waiting room (or give up your admission).
-- ARGV[1]=userId
redis.call('ZREM', 'queue:wait', ARGV[1])
redis.call('ZREM', 'queue:adm', ARGV[1])
redis.call('DEL', 'admit:' .. ARGV[1])
redis.call('HDEL', 'queue:init', ARGV[1])
return '1'
