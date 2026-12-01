-- One cluster-wide budget for automatic recovery and operator replay. All keys share {dispatch}.
local budget, order = KEYS[1], KEYS[2]
local rate, cooldown = tonumber(ARGV[1]), tonumber(ARGV[2])
if not rate or rate < 1 or not cooldown or cooldown < 1000 then return 'INVALID' end
if redis.call('EXISTS', order) == 1 then return 'COOLDOWN' end
local clock = redis.call('TIME')
local now = tonumber(clock[1]) * 1000 + math.floor(tonumber(clock[2]) / 1000)
local last = tonumber(redis.call('HGET', budget, 'at')) or now
local tokens = tonumber(redis.call('HGET', budget, 'tokens')) or rate
tokens = math.min(rate, tokens + math.max(0, now - last) * rate / 1000)
if tokens < 1 then return 'LIMITED' end
redis.call('HSET', budget, 'at', math.max(now, last), 'tokens', tokens - 1)
redis.call('PEXPIRE', budget, 60000)
redis.call('SET', order, '1', 'PX', cooldown)
return 'ALLOWED'
