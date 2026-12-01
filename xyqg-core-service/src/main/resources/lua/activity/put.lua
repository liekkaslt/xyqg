local floor=tonumber(redis.call('GET',KEYS[2]) or '0')
if tonumber(ARGV[1])<floor then return 0 end
redis.call('SET',KEYS[2],ARGV[1])
redis.call('SET',KEYS[1],ARGV[2],'EX',ARGV[3])
redis.call('DEL',KEYS[3])
return 1
