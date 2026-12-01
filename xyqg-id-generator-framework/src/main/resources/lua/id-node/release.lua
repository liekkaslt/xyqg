if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
local floor = tonumber(ARGV[2])
if not floor or floor < 0 or floor ~= math.floor(floor) then return 0 end
redis.call('SET', KEYS[2], string.format('%.0f', floor))
redis.call('DEL', KEYS[1])
return 1
