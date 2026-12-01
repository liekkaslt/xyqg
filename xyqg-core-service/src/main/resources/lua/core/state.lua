-- All keys use the same voucher hash tag. IDs stay strings; every operation validates before writing.
-- 1 stock; 2 claims; 3 reservations; 4 pending; 5 wait queue; 6 wait members; 7 wait state; 8 wait sequence; 9 sale plan.
local op = ARGV[1]
local roles = {'stock','claims','reservations','pending','wait-queue','wait-members','wait-state','wait-sequence','sale-plan'}
local kinds = {'string','hash','hash','zset','zset','set','hash','string','string'}
local function response(code, values)
    local result = values or {}; result.code = code; return cjson.encode(result)
end
local function compatible(index)
    local t = redis.call('TYPE',KEYS[index]); t = type(t)=='table' and t.ok or t
    return t=='none' or t==kinds[index]
end
local function bad(first,last)
    for i=first,last do if not compatible(i) then return roles[i] end end
end
local function decoded(raw)
    if not raw or raw=='' then return nil end
    local ok, value = pcall(cjson.decode,raw)
    return ok and type(value)=='table' and value or nil
end
local function integer(n,minimum,maximum)
    return type(n)=='number' and n>=minimum and n<=maximum and n==math.floor(n)
end
local function id(s)
    return type(s)=='string' and string.match(s,'^[1-9]%d*$') and #s<=19
        and (#s<19 or s<='9223372036854775807')
end
local voucher=string.match(KEYS[1],':{(%d+)}:stock$')
if not id(voucher) then return response('CONFLICT') end
local function identity(r)
    return r and id(r.orderId) and id(r.traceId) and id(r.userId) and r.voucherId==voucher and r.quantity==1
end
local function reservation(r)
    return identity(r) and integer(r.reservedAtMs,0,9007199254740991)
        and integer(r.validUntilMs,r.reservedAtMs,9007199254740991)
        and (r.status=='RESERVED' or r.status=='CONFIRMED' or r.status=='RELEASED')
end
local function same(r,e)
    return reservation(r) and identity(e) and r.traceId==e.traceId and r.orderId==e.orderId
        and r.userId==e.userId and r.voucherId==e.voucherId
        and r.reservedAtMs==e.reservedAtMs and r.validUntilMs==e.validUntilMs
end
local function nowMs()
    local t=redis.call('TIME'); return tonumber(t[1])*1000+math.floor(tonumber(t[2])/1000)
end
local function stock()
    if not compatible(1) then return nil,'STOCK_INVALID' end
    local raw=redis.call('GET',KEYS[1]); if not raw then return nil,'STOCK_MISSING' end
    local n=tonumber(raw)
    if not n or not integer(n,0,2147483647) or raw~=string.format('%.0f',n) then return nil,'STOCK_INVALID' end
    return n
end
local function window(raw)
    local w=decoded(raw)
    if w and integer(w.beginMs,0,9007199254740991) and integer(w.endMs,w.beginMs+1,9007199254740991)
        and integer(w.status,0,255) then return w end
end
local function currentPlanWindow()
    if not compatible(9) then return nil end
    local raw=redis.call('GET',KEYS[9]);local p=decoded(raw)
    if not p or p.state~='ACTIVE' or not integer(p.version,1,2147483647) then return nil end
    return window(raw)
end
local function readEntry(user)
    local e=decoded(redis.call('HGET',KEYS[7],user))
    if not e or e.userId~=user or e.voucherId~=voucher or not id(e.registrationId) or not id(e.orderId) or not id(e.traceId)
        or not integer(e.sequence,1,2147483647) or not integer(e.joinedAtMs,0,9007199254740991)
        or not integer(e.beginMs,0,9007199254740991) or not integer(e.endMs,e.beginMs+1,9007199254740991)
        or (e.status~='WAITING' and e.status~='RESERVED' and e.status~='CREATED' and e.status~='CANCELED'
            and e.status~='EXPIRED' and e.status~='INELIGIBLE') then return nil end
    -- Copy canonical fields only; malformed unrelated JSON values cannot cause a late encoding failure.
    return {userId=e.userId,voucherId=e.voucherId,registrationId=e.registrationId,orderId=e.orderId,traceId=e.traceId,
        sequence=e.sequence,joinedAtMs=e.joinedAtMs,beginMs=e.beginMs,endMs=e.endMs,status=e.status,
        allocatedAtMs=integer(e.allocatedAtMs,0,9007199254740991) and e.allocatedAtMs or 0,
        reason=type(e.reason)=='string' and e.reason or ''}
end
local function queueView(e)
    local rank=e.status=='WAITING' and redis.call('ZRANK',KEYS[5],e.userId) or false
    return {entry=e,position=rank and rank+1 or 0,waiting=redis.call('ZCARD',KEYS[5])}
end
local function updatePlan(plan,e)
    plan.updates[#plan.updates+1]={entry=e,encoded=cjson.encode(e)}
end
local function allocationPlan(now,w)
    local invalid=bad(5,8); if invalid then return nil,invalid end
    local plan={updates={}}
    if not w then return plan end -- Metadata unavailable: release remains independent of the cache/ID generator.
    for _,user in ipairs(redis.call('ZRANGE',KEYS[5],0,15)) do
        local e=readEntry(user)
        if not e then return nil,'wait-state' end
        if e.status~='WAITING' then updatePlan(plan,e)
        elseif redis.call('SISMEMBER',KEYS[6],user)~=1
            or tonumber(redis.call('ZSCORE',KEYS[5],user))~=e.sequence then return nil,'wait-members'
        else
            local claim=redis.call('HGET',KEYS[2],user)
            if claim then
                local r=decoded(redis.call('HGET',KEYS[3],claim))
                if not reservation(r) or r.traceId~=claim or r.userId~=user or r.voucherId~=e.voucherId
                    or r.status=='RELEASED' then return nil,'claims' end
                e.orderId=r.orderId;e.traceId=r.traceId;e.status=r.status=='CONFIRMED' and 'CREATED' or 'RESERVED'
                e.allocatedAtMs=r.reservedAtMs
                e.reason='已有领取请求';updatePlan(plan,e)
            elseif w.status~=1 or now>=w.endMs then
                e.status='EXPIRED';e.reason='活动已结束或已停止候补';updatePlan(plan,e)
            elseif now<w.beginMs then return plan
            else
                if redis.call('HEXISTS',KEYS[3],e.traceId)==1 then return nil,'reservations' end
                plan.candidate=e;return plan
            end
        end
    end
    return plan
end
local function prepareAllocation(plan,now,seconds,previous)
    if not plan.candidate then return end
    local e=plan.candidate
    local r={userId=e.userId,voucherId=e.voucherId,orderId=e.orderId,traceId=e.traceId,quantity=1,
        reservedAtMs=now,validUntilMs=now+seconds*1000,status='RESERVED',source='WAITLIST',waitRegistrationId=e.registrationId}
    if previous then r.handoffFromTraceId=previous end
    e.status='RESERVED';e.reason='已分配库存，正在处理';e.allocatedAtMs=now
    plan.reservation=r;plan.encodedReservation=cjson.encode(r);plan.encodedEntry=cjson.encode(e)
end
local function applyPlan(plan,score)
    for _,change in ipairs(plan.updates) do
        local e=change.entry
        redis.call('ZREM',KEYS[5],e.userId);redis.call('SREM',KEYS[6],e.userId)
        redis.call('HSET',KEYS[7],e.userId,change.encoded)
    end
    if plan.reservation then
        local r=plan.reservation
        redis.call('ZREM',KEYS[5],r.userId);redis.call('SREM',KEYS[6],r.userId)
        redis.call('HSET',KEYS[7],r.userId,plan.encodedEntry)
        redis.call('HSET',KEYS[2],r.userId,r.traceId);redis.call('HSET',KEYS[3],r.traceId,plan.encodedReservation)
        redis.call('ZADD',KEYS[4],score,r.traceId)
    end
end
local function terminalEntry(r,target)
    if r.source~='WAITLIST' then return nil end
    local invalid=bad(5,8);if invalid then return invalid end
    local e=readEntry(r.userId);if not e then return 'wait-state' end
    if e.registrationId~=r.waitRegistrationId or e.orderId~=r.orderId or e.traceId~=r.traceId then return nil end
    e.status=target=='CONFIRMED' and 'CREATED' or 'CANCELED'
    e.reason=target=='CONFIRMED' and '候补领取成功' or '本次候补请求已取消'
    redis.call('HSET',KEYS[7],e.userId,cjson.encode(e))
    return nil
end

-- Read operations classify corrupt key types separately from transient Redis connection failures.
if op=='plan-window' then
    local w=currentPlanWindow();return w and response('OK',{window=w}) or response('PLAN_UNAVAILABLE')
elseif op=='stock' then
    if not compatible(1) then return response('CORRUPT',{role='stock'}) end
    return response('OK',{value=redis.call('GET',KEYS[1]) or false})
elseif op=='schema' then
    local invalid=bad(ARGV[2]=='queue' and 5 or 1,ARGV[2]=='queue' and 8 or 4)
    return invalid and response('CORRUPT',{role=invalid}) or response('OK')
elseif op=='wait-count' then
    local invalid=bad(5,8);if invalid then return response('CORRUPT',{role=invalid}) end
    return response('OK',{waiting=redis.call('ZCARD',KEYS[5])})
elseif op=='queue-check' then
    local invalid=bad(1,8);if invalid then return response('CORRUPT',{role=invalid}) end
    local n=stock();if not n then return response('CORRUPT',{role='stock'}) end
    local plan,role=allocationPlan(nowMs(),{beginMs=0,endMs=9007199254740991,status=1})
    return plan and response('OK') or response('CORRUPT',{role=role})
elseif op=='wait-terminal-check' then
    local invalid=bad(2,8);if invalid then return response('CORRUPT',{role=invalid}) end
    local expected=decoded(ARGV[2]);local target=ARGV[3]
    if not identity(expected) or (target~='CONFIRMED' and target~='RELEASED') then return response('CONFLICT') end
    local r=decoded(redis.call('HGET',KEYS[3],expected.traceId))
    if not same(r,expected) or r.status~=target or r.source~='WAITLIST' or not id(r.waitRegistrationId) then
        return response('CORRUPT',{role='reservations'})
    end
    local e=readEntry(r.userId)
    if not e then return response('CORRUPT',{role='wait-state'}) end
    if e.registrationId==r.waitRegistrationId then
        if e.orderId~=r.orderId or e.traceId~=r.traceId or e.allocatedAtMs~=r.reservedAtMs
            or e.status~=(target=='CONFIRMED' and 'CREATED' or 'CANCELED') then
            return response('CORRUPT',{role='wait-state'})
        end
    elseif target~='RELEASED' or e.orderId==r.orderId or e.traceId==r.traceId then
        return response('CORRUPT',{role='wait-state'})
    end
    -- A canceled registration may be superseded. Validate its current replacement without modifying it.
    local score=redis.call('ZSCORE',KEYS[5],e.userId);local member=redis.call('SISMEMBER',KEYS[6],e.userId)
    if e.status=='WAITING' then
        if tonumber(score)~=e.sequence or member~=1 then return response('CORRUPT',{role='wait-members'}) end
    elseif score or member~=0 then return response('CORRUPT',{role='wait-members'}) end
    if e.allocatedAtMs>0 then
        if e.status~='RESERVED' and e.status~='CREATED' and e.status~='CANCELED' then return response('CORRUPT',{role='wait-state'}) end
        local current=decoded(redis.call('HGET',KEYS[3],e.traceId))
        local state=e.status=='CREATED' and 'CONFIRMED' or (e.status=='CANCELED' and 'RELEASED' or 'RESERVED')
        if not reservation(current) or current.userId~=e.userId or current.orderId~=e.orderId or current.traceId~=e.traceId
            or current.source~='WAITLIST' or current.waitRegistrationId~=e.registrationId
            or current.reservedAtMs~=e.allocatedAtMs or current.status~=state then
            return response('CORRUPT',{role='wait-state'})
        end
    elseif e.status=='RESERVED' or e.status=='CREATED' then return response('CORRUPT',{role='wait-state'})
    end
    return response('OK')
elseif op=='get' or op=='claim' then
    local trace=ARGV[2]
    if op=='claim' then
        if not compatible(2) then return response('CORRUPT',{role='claims'}) end
        trace=redis.call('HGET',KEYS[2],ARGV[2]);if not trace then return response('OK') end
    end
    if not compatible(3) then return response('CORRUPT',{role='reservations'}) end
    local raw=redis.call('HGET',KEYS[3],trace)
    if not raw and op=='get' then return response('OK') end
    local r=decoded(raw)
    if not reservation(r) or r.traceId~=trace or (op=='claim' and r.userId~=ARGV[2]) then
        return response('CORRUPT',{role='reservations'})
    end
    return response('OK',{reservation=r})
elseif op=='snapshot' then
    local invalid=bad(1,4);if invalid then return response('CORRUPT',{role=invalid}) end
    local raw=redis.call('HGET',KEYS[3],ARGV[2]);local r=decoded(raw)
    if raw and (not reservation(r) or r.traceId~=ARGV[2]) then return response('CORRUPT',{role='reservations'}) end
    return response('OK',{reservation=r,claim=redis.call('HGET',KEYS[2],ARGV[3]) or '',
        pending=redis.call('ZSCORE',KEYS[4],ARGV[2])~=false,stock=redis.call('GET',KEYS[1]) or ''})
elseif op=='scan' then
    if not compatible(3) then return response('CORRUPT',{role='reservations'}) end
    local count=tonumber(ARGV[3]);if not integer(count,1,10000) then return response('CONFLICT') end
    local page=redis.call('HSCAN',KEYS[3],ARGV[2],'COUNT',count);local traces={}
    for i=1,#page[2],2 do traces[#traces+1]=page[2][i] end
    return response('OK',{cursor=page[1],traces=traces})
elseif op=='due' or op=='postpone' then
    if not compatible(4) then return response('CORRUPT',{role='pending'}) end
    if op=='due' then return response('OK',{traces=redis.call('ZRANGEBYSCORE',KEYS[4],0,ARGV[2],'LIMIT',0,ARGV[3])}) end
    redis.call('ZADD',KEYS[4],'XX',ARGV[3],ARGV[2]);return response('OK')
end

local invalid=bad(2,4)
if invalid then return response((op=='reserve') and 'BROKEN' or ((op=='settle' or op=='restore') and 'CONFLICT' or 'CORRUPT'),{role=invalid}) end

if op=='reserve' then
    local r=decoded(ARGV[2]);if not identity(r) or not integer(r.reservedAtMs,0,9007199254740991) then return response('CONFLICT') end
    if not compatible(1) then return response('STOCK_INVALID') end
    local claim=redis.call('HGET',KEYS[2],r.userId)
    if claim then
        local previous=decoded(redis.call('HGET',KEYS[3],claim))
        if not reservation(previous) or previous.traceId~=claim or previous.userId~=r.userId or previous.voucherId~=r.voucherId
            or previous.status=='RELEASED' then return response('BROKEN') end
        return response('EXISTING',{reservation=previous})
    end
    local now=nowMs();local begin=tonumber(ARGV[3]);local finish=tonumber(ARGV[4]);local seconds=tonumber(ARGV[6]);local resend=tonumber(ARGV[7])
    if not integer(begin,0,9007199254740991) or not integer(finish,begin+1,9007199254740991)
        or not integer(seconds,1,86400) or not integer(resend,1,3600000) then return response('CONFLICT') end
    local policy=currentPlanWindow();if not policy then return response('PLAN_UNAVAILABLE') end
    begin=policy.beginMs;finish=policy.endMs
    if now<begin then return response('NOT_STARTED') end
    if now>=finish then return response('ENDED') end
    if policy.status~=1 then return response('UNAVAILABLE') end
    invalid=bad(5,8);if invalid then return response('BROKEN') end
    if redis.call('ZCARD',KEYS[5])>0 then return response('WAITLIST_REQUIRED') end
    local n,code=stock();if not n then return response(code) end
    if n<1 then return response('SOLD_OUT') end
    r.status='RESERVED';r.validUntilMs=now+seconds*1000
    local encoded=cjson.encode(r)
    redis.call('DECR',KEYS[1]);redis.call('HSET',KEYS[2],r.userId,r.traceId)
    redis.call('HSET',KEYS[3],r.traceId,encoded);redis.call('ZADD',KEYS[4],now+resend,r.traceId)
    return response('RESERVED',{reservation=r})
elseif op=='restore' then
    local e=decoded(ARGV[2]);if not identity(e) then return response('CONFLICT') end
    local r=decoded(redis.call('HGET',KEYS[3],e.traceId))
    if not r then return response('MISSING') end
    if not same(r,e) then return response('CONFLICT') end
    if r.status~='RESERVED' then return response('TERMINAL') end
    if redis.call('HGET',KEYS[2],r.userId)~=r.traceId then return response('CONFLICT') end
    local n,code=stock();if not n then return response(code) end
    local resend=tonumber(ARGV[3]);if not integer(resend,1,3600000) then return response('CONFLICT') end
    redis.call('ZADD',KEYS[4],'NX',nowMs()+resend,r.traceId);return response('DONE')
elseif op=='settle' then
    local e=decoded(ARGV[2]);local target=ARGV[3]
    if not identity(e) or (target~='CONFIRMED' and target~='RELEASED') then return response('CONFLICT') end
    local claim=redis.call('HGET',KEYS[2],e.userId);local raw=redis.call('HGET',KEYS[3],e.traceId)
    local r=decoded(raw)
    if not raw then
        if target~='CONFIRMED' then return response('MISSING') end
        if claim and claim~=e.traceId then return response('CONFLICT') end
        e.status='CONFIRMED';local encoded=cjson.encode(e)
        redis.call('HSET',KEYS[3],e.traceId,encoded);redis.call('HSET',KEYS[2],e.userId,e.traceId)
        redis.call('ZREM',KEYS[4],e.traceId);return response('DONE')
    end
    if not same(r,e) then return response('CONFLICT') end
    if r.status==target then
        if target=='CONFIRMED' then
            if claim and claim~=r.traceId then return response('CONFLICT') end
            redis.call('HSET',KEYS[2],r.userId,r.traceId)
        elseif claim==r.traceId then redis.call('HDEL',KEYS[2],r.userId) end
        redis.call('ZREM',KEYS[4],r.traceId)
        local nextReservation=nil
        if id(r.handoffTraceId) then
            local next=decoded(redis.call('HGET',KEYS[3],r.handoffTraceId))
            if reservation(next) and next.status=='RESERVED' and next.handoffFromTraceId==r.traceId then nextReservation=next end
        end
        return response('DONE',{allocation=nextReservation,terminalError=terminalEntry(r,target)})
    end
    if r.status~='RESERVED' then return response('CONFLICT') end
    if target=='CONFIRMED' then
        if claim and claim~=r.traceId then return response('CONFLICT') end
        r.status=target;local encoded=cjson.encode(r)
        redis.call('HSET',KEYS[3],r.traceId,encoded);redis.call('HSET',KEYS[2],r.userId,r.traceId)
        redis.call('ZREM',KEYS[4],r.traceId);return response('DONE',{terminalError=terminalEntry(r,target)})
    end
    local n,code=stock();if not n then return response(code) end
    if n>=2147483647 then return response('STOCK_INVALID') end
    local seconds=tonumber(ARGV[5]);if not integer(seconds,1,86400) then return response('CONFLICT') end
    local now=nowMs();local plan,queueError=allocationPlan(now,window(ARGV[4]) and currentPlanWindow() or nil)
    if plan then prepareAllocation(plan,now,seconds,r.traceId) end
    r.status=target
    if plan and plan.reservation then r.handoffTraceId=plan.reservation.traceId end
    local encoded=cjson.encode(r)
    -- One released unit is either transferred to one waiter, or returned to available inventory.
    if not plan or not plan.reservation then redis.call('INCR',KEYS[1]) end
    if claim==r.traceId then redis.call('HDEL',KEYS[2],r.userId) end
    redis.call('HSET',KEYS[3],r.traceId,encoded);redis.call('ZREM',KEYS[4],r.traceId)
    if plan then applyPlan(plan,now) end -- Due immediately if Java exits before dispatching the new reservation.
    local terminalError=terminalEntry(r,target)
    return response('DONE',{allocation=plan and plan.reservation or nil,queueError=queueError,terminalError=terminalError})
end

invalid=bad(5,8);if invalid then return response('CORRUPT',{role=invalid}) end
if op=='join' then
    local e=decoded(ARGV[2]);local w=window(ARGV[3]);local capacity=tonumber(ARGV[4]);local now=nowMs()
    if not e or not id(e.userId) or e.voucherId~=voucher or not id(e.registrationId) or not id(e.orderId) or not id(e.traceId)
        or not w or not integer(capacity,1,100000) then return response('CONFLICT') end
    local claim=redis.call('HGET',KEYS[2],e.userId)
    if claim then
        local r=decoded(redis.call('HGET',KEYS[3],claim))
        if not reservation(r) or r.traceId~=claim or r.userId~=e.userId or r.voucherId~=e.voucherId
            or r.status=='RELEASED' then return response('CORRUPT',{role='claims'}) end
        return response('CLAIMED',{reservation=r})
    end
    local previous=readEntry(e.userId)
    if previous and previous.status=='WAITING' then
        if not redis.call('ZSCORE',KEYS[5],e.userId) or redis.call('SISMEMBER',KEYS[6],e.userId)~=1 then return response('CORRUPT',{role='wait-members'}) end
        return response('EXISTING',queueView(previous))
    end
    if previous and (previous.status=='RESERVED' or previous.status=='CREATED') then
        local original=decoded(redis.call('HGET',KEYS[3],previous.traceId))
        if not reservation(original) or original.status~='RELEASED' then return response('CORRUPT',{role='claims'}) end
    end
    if redis.call('ZSCORE',KEYS[5],e.userId) or redis.call('SISMEMBER',KEYS[6],e.userId)==1
        or (redis.call('HEXISTS',KEYS[7],e.userId)==1 and not previous) then return response('CORRUPT',{role='wait-state'}) end
    w=currentPlanWindow();if not w then return response('PLAN_UNAVAILABLE') end
    if now<w.beginMs then return response('NOT_STARTED') end
    if now>=w.endMs then return response('ENDED') end
    if w.status~=1 then return response('UNAVAILABLE') end
    local n,code=stock();if not n then return response(code) end
    if n>0 and redis.call('ZCARD',KEYS[5])==0 then return response('STOCK_AVAILABLE') end
    if redis.call('ZCARD',KEYS[5])>=capacity then return response('QUEUE_FULL') end
    local raw=redis.call('GET',KEYS[8]);local seq=raw and tonumber(raw) or 0
    if not integer(seq,0,2147483646) or (raw and raw~=string.format('%.0f',seq)) then return response('CORRUPT',{role='wait-sequence'}) end
    e={userId=e.userId,voucherId=e.voucherId,registrationId=e.registrationId,orderId=e.orderId,traceId=e.traceId,
        joinedAtMs=now,sequence=seq+1,status='WAITING',beginMs=w.beginMs,endMs=w.endMs,reason='等待回流库存'}
    local encoded=cjson.encode(e)
    redis.call('SET',KEYS[8],seq+1);redis.call('ZADD',KEYS[5],seq+1,e.userId)
    redis.call('SADD',KEYS[6],e.userId);redis.call('HSET',KEYS[7],e.userId,encoded)
    return response('JOINED',queueView(e))
elseif op=='wait-current' or op=='wait-cancel' then
    local user=ARGV[2];if not id(user) then return response('CONFLICT') end
    local e=readEntry(user)
    if not e then
        if redis.call('HEXISTS',KEYS[7],user)==1 or redis.call('ZSCORE',KEYS[5],user)
            or redis.call('SISMEMBER',KEYS[6],user)==1 then return response('CORRUPT',{role='wait-state'}) end
        return response('OK')
    end
    if op=='wait-cancel' then
        if e.registrationId~=ARGV[3] then return response('STALE',queueView(e)) end
        if e.status=='WAITING' then
            e.status='CANCELED';e.reason='已退出候补';local encoded=cjson.encode(e)
            redis.call('ZREM',KEYS[5],user);redis.call('SREM',KEYS[6],user);redis.call('HSET',KEYS[7],user,encoded)
        end
    elseif e.status=='WAITING' and (not redis.call('ZSCORE',KEYS[5],user) or redis.call('SISMEMBER',KEYS[6],user)~=1) then
        return response('CORRUPT',{role='wait-members'})
    end
    return response('OK',queueView(e))
elseif op=='allocate' then
    local w=window(ARGV[2]);local seconds=tonumber(ARGV[3]);local resend=tonumber(ARGV[4])
    if not w or not integer(seconds,1,86400) or not integer(resend,1,3600000) then return response('CONFLICT') end
    w=currentPlanWindow();if not w then return response('EMPTY') end
    local n,code=stock();if not n then return response(code) end
    local now=nowMs();local plan,role=allocationPlan(now,w)
    if not plan then return response('CORRUPT',{role=role}) end
    if plan.candidate and n<1 then return response('EMPTY') end
    prepareAllocation(plan,now,seconds,nil)
    if plan.reservation then redis.call('DECR',KEYS[1]) end
    applyPlan(plan,now+resend)
    return response(plan.reservation and 'ALLOCATED' or (#plan.updates>0 and 'CLEANED' or 'EMPTY'),{reservation=plan.reservation})
end
return response('CONFLICT')
