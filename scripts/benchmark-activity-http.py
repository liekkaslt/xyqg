"""Read-only, paced activity-detail sampling. Does not claim saturated capacity or cache speedup."""
from pathlib import Path
import argparse,concurrent.futures,datetime,json,math,os,re,statistics,threading,time,urllib.error,urllib.parse,urllib.request

def stats(values):
    if not values:return {'samples':0}
    ordered=sorted(values)
    percentile=lambda p:round(ordered[max(0,math.ceil(len(ordered)*p)-1)],3)
    return dict(samples=len(values),mean=round(statistics.mean(values),3),p50=percentile(.5),p95=percentile(.95),p99=percentile(.99),max=round(ordered[-1],3))

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base-url',default='http://127.0.0.1:8085');parser.add_argument('--voucher-id',type=int,default=900001)
    parser.add_argument('--requests',type=int,default=120);parser.add_argument('--concurrency',default='1,4,8');parser.add_argument('--qps',type=float,default=20)
    parser.add_argument('--output',type=Path,default=Path('.work/final-acceptance/activity-http.json'))
    args=parser.parse_args();levels=args.concurrency.split(',');origin=urllib.parse.urlsplit(args.base_url)
    if origin.scheme not in ('http','https') or not origin.hostname or origin.username or origin.password or origin.query or origin.fragment:parser.error('base URL must be an HTTP(S) origin without credentials/query/fragment')
    if not 1<=args.voucher_id<=9223372036854775807 or not 20<=args.requests<=5000 or not 0<args.qps<=100 or not 1<=len(levels)<=5 or any(not n.isdigit() or not 1<=int(n)<=16 for n in levels):parser.error('requests 20..5000; qps up to 100; up to five concurrency levels in 1..16')
    base=args.base_url.rstrip('/');url=base+'/voucher/'+str(args.voucher_id)+'/detail'
    def read():
        start=time.perf_counter_ns()
        try:
            opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
            with opener.open(url,timeout=5) as response:value=json.load(response)
            if not value.get('success'):return False,(time.perf_counter_ns()-start)/1e6,'business:'+str(value.get('errorMsg',''))[:120]
            if str(value.get('data',{}).get('id'))!=str(args.voucher_id):return False,(time.perf_counter_ns()-start)/1e6,'unexpected-activity-id'
            return True,(time.perf_counter_ns()-start)/1e6,'ok'
        except (OSError,ValueError,urllib.error.HTTPError) as error:return False,(time.perf_counter_ns()-start)/1e6,type(error).__name__
    token=os.environ.get('XYQG_METRICS_TOKEN','')
    def counters():
        if not token:return None
        request=urllib.request.Request(base+'/actuator/prometheus',headers={'Authorization':'Bearer '+token})
        try:
            opener=urllib.request.build_opener(urllib.request.ProxyHandler({}));wire=opener.open(request,timeout=5).read().decode('utf-8');result={}
            for line in wire.splitlines():
                if not line.startswith('activity_cache_requests_total{'):continue
                label=re.search(r'result="([^"\\]+)"',line)
                if label:result[label[1]]=result.get(label[1],0)+float(line.rsplit(' ',1)[1])
            return result
        except (OSError,ValueError):return None
    cold=[]
    for attempt in range(20):
        result=read();cold.append({'success':result[0],'latencyMs':round(result[1],3),'reason':result[2]})
        if result[0]:break
        if result[2]!='business:活动查询繁忙，请稍后重试':raise SystemExit('Activity preflight failed: '+result[2])
        time.sleep(.2)
    else:raise SystemExit('Activity preflight exhausted the bounded cold-load retries')
    # Normal requests warm the real cache; no flushes or business writes are used.
    warmup=[]
    for _ in range(40):
        result=read();warmup.append({'success':result[0],'latencyMs':round(result[1],3),'reason':result[2]})
        if not result[0] and result[2]!='business:活动查询繁忙，请稍后重试':raise SystemExit('Warmup failed: '+result[2])
        time.sleep(.05)
    if sum(row['success'] for row in warmup)<20:raise SystemExit('Warmup did not reach a stable readable state')
    rounds=[]
    for level in levels:
        before=counters();begin=time.perf_counter()
        schedule=[begin];schedule_lock=threading.Lock()
        def request(index):
            with schedule_lock:
                due=max(time.perf_counter(),schedule[0]);schedule[0]=due+1/args.qps
            delay=due-time.perf_counter()
            if delay>0:time.sleep(delay)
            return read()
        with concurrent.futures.ThreadPoolExecutor(max_workers=int(level)) as pool:results=list(pool.map(request,range(args.requests)))
        elapsed=time.perf_counter()-begin;after=counters();errors={}
        for valid,_,reason in results:
            if not valid:errors[reason]=errors.get(reason,0)+1
        delta=None if before is None or after is None else {key:after.get(key,0)-before.get(key,0) for key in sorted(set(before)|set(after))}
        row=dict(concurrency=int(level),requests=args.requests,successful=sum(1 for x in results if x[0]),errors=errors,offeredQps=args.qps,elapsedSeconds=round(elapsed,3),achievedRequestsPerSecond=round(args.requests/elapsed,3),httpLatencyMs=stats([x[1] for x in results if x[0]]),instanceCacheCounterDelta=delta)
        rounds.append(row);print('ACTIVITY_HTTP_ROUND '+json.dumps(row,ensure_ascii=False),flush=True)
        if errors:break
    report=dict(recordedAt=datetime.datetime.now(datetime.timezone.utc).isoformat(),status='PASSED' if all(not row['errors'] for row in rounds) else 'FAILED',baseUrl=base,voucherId=str(args.voucher_id),scope='当前实例活动详情HTTP只读取样，包含客户端新建连接；目标供给速率，非饱和容量测试；缓存计数是实例全局增量，可能含其他请求，不用于推导无缓存基线提升比例',coldPreflight=cold,warmup=warmup,rounds=rounds)
    args.output.parent.mkdir(parents=True,exist_ok=True);args.output.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
    if report['status']!='PASSED':raise SystemExit(1)
    print('ACTIVITY_HTTP_PASS report='+str(args.output),flush=True)
if __name__=='__main__':main()
