if (redis.call('GET',KEYS[2]) or '0')~=ARGV[1] then return 0 end
if redis.call('EXISTS',KEYS[1])==1 then return 0 end
redis.call('SET',KEYS[3],'1','EX',ARGV[2]); return 1
