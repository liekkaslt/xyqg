local function decoded(raw)
    if not raw then return nil end
    local ok,p=pcall(cjson.decode,raw)
    if not ok or type(p)~='table' or (p.state~='ACTIVE' and p.state~='CHANGING')
        or type(p.version)~='number' or p.version<1 or p.version>2147483647 or p.version~=math.floor(p.version)
        or type(p.beginMs)~='number' or type(p.endMs)~='number' or p.beginMs<0 or p.endMs<=p.beginMs
        or p.endMs>9007199254740991 or type(p.status)~='number' then return nil end
    return p
end
local t=redis.call('TYPE',KEYS[1]);t=type(t)=='table' and t.ok or t
if t~='none' and t~='string' then return 'CORRUPT' end
local raw=redis.call('GET',KEYS[1]);local previous=decoded(raw)
if raw and not previous then return 'CORRUPT' end
local target=decoded(ARGV[3]);if not target then return 'CONFLICT' end
if ARGV[1]=='activate' then
    if (raw or '')~=ARGV[2] or (previous and previous.version>target.version) then return 'STALE' end
    if target.state~='ACTIVE' then return 'CONFLICT' end
    redis.call('SET',KEYS[1],ARGV[3]);return 'OK'
elseif ARGV[1]=='begin' then
    if target.state~='CHANGING' or (previous and (previous.state~='ACTIVE' or previous.version~=target.version)) then return 'BUSY' end
    local now=redis.call('TIME');local ms=tonumber(now[1])*1000+math.floor(tonumber(now[2])/1000)
    if ms>=target.beginMs then return 'STARTED' end
    for i=2,4 do
        local kind=redis.call('TYPE',KEYS[i]);kind=type(kind)=='table' and kind.ok or kind
        if kind~='none' and kind~=(i==4 and 'zset' or 'hash') then return 'CORRUPT' end
    end
    if redis.call('HLEN',KEYS[2])>0 or redis.call('HLEN',KEYS[3])>0 or redis.call('ZCARD',KEYS[4])>0 then return 'ACCEPTED' end
    redis.call('SET',KEYS[1],ARGV[3]);return 'OK'
end
return 'CONFLICT'
