if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
local ttl = tonumber(ARGV[2])
local raw = redis.call('GET', KEYS[2])
local previous = raw and tonumber(raw)
if not ttl or ttl < 10000 or ttl > 120000 or ttl ~= math.floor(ttl)
    or not previous or previous < 0 or previous ~= math.floor(previous)
    or raw ~= string.format('%.0f', previous) then return 0 end
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
local last = math.max(previous, now + ttl)
redis.call('SET', KEYS[2], string.format('%.0f', last))
redis.call('PEXPIRE', KEYS[1], ttl)
return last
