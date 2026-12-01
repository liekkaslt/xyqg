local floor=tonumber(redis.call('GET',KEYS[2]) or '0')
local version=tonumber(ARGV[1])
if version<floor then return 0 end
if version>floor then redis.call('SET',KEYS[2],ARGV[1]); redis.call('DEL',KEYS[1]) end
redis.call('DEL',KEYS[3])
return 1
