local ttl = tonumber(ARGV[2])
if not ttl or ttl < 10000 or ttl > 120000 or ttl ~= math.floor(ttl) then
    return redis.error_reply('invalid node lease TTL')
end
if redis.call('EXISTS', KEYS[1]) == 1 then return {0, 0, 0} end
local raw = redis.call('GET', KEYS[2])
local previous = raw and tonumber(raw) or 0
if not previous or previous < 0 or previous ~= math.floor(previous)
    or (raw and raw ~= string.format('%.0f', previous)) then
    return redis.error_reply('invalid node timestamp fence')
end
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
local first = previous + 1
local last = math.max(now + ttl, first)
redis.call('SET', KEYS[1], ARGV[1], 'PX', ttl)
redis.call('SET', KEYS[2], string.format('%.0f', last))
return {1, first, last}
