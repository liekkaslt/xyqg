-- KEYS: activity, user, IP; ARGV: windowMillis, capacity per bucket.
-- All balances are checked before any writes. Rejection consumes no quota.
local t = redis.call('TIME')
local now = tonumber(t[1])*1000 + math.floor(tonumber(t[2])/1000)
local balances, windows = {}, {}
local codes = {10015, 10008, 10007}
for i=1,3 do
    local window, capacity = tonumber(ARGV[i*2-1]), tonumber(ARGV[i*2])
    if KEYS[i] and KEYS[i] ~= '' and window > 0 and capacity > 0 then
        local values = redis.call('HMGET', KEYS[i], 'tokens', 'last_ms')
        local tokens, last = tonumber(values[1]) or capacity, tonumber(values[2]) or now
        local balance = math.min(capacity, tokens + math.max(0, now-last)*capacity/window)
        if balance < 1 then return codes[i] end
        balances[i], windows[i] = balance, window
    end
end
for i=1,3 do
    if balances[i] then
        redis.call('HSET', KEYS[i], 'tokens', balances[i]-1, 'last_ms', now)
        redis.call('PEXPIRE', KEYS[i], windows[i]*2)
    end
end
return 0
