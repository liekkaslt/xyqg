"""Live cache verification against two isolated backends and a real JD HotKey Worker.
Creates one future activity; never claims a coupon or changes the original activity.
Run only against temporary instances configured with the fixture manager ID.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta
import json
from pathlib import Path
import re
import time
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]

def request(base, path, method='GET', data=None, token=None, form=False, raw=False):
    headers = {'Authorization': token} if token else {}
    if data is not None:
        headers['Content-Type'] = 'application/x-www-form-urlencoded' if form else 'application/json'
        data = (urlencode(data) if form else json.dumps(data)).encode()
    req = Request(base + path, data=data, headers=headers, method=method)
    try:
        with urlopen(req, timeout=10) as response:
            body = response.read().decode()
            return response.status, body if raw else json.loads(body)
    except HTTPError as error:
        return error.code, error.read().decode()

def ok(base, path, **kwargs):
    status, result = request(base, path, **kwargs)
    assert status == 200 and result.get('success'), (path, status, result)
    return result.get('data')

def detail(base, activity_id):
    last = None
    for _ in range(12):
        status, result = request(base, f'/voucher/{activity_id}/detail')
        if status == 200 and result.get('success'):
            return result['data']
        last = result
        time.sleep(.12)
    raise AssertionError(('Detail never became available', base, last))

def metrics(base, token):
    status, body = request(base, '/actuator/prometheus', token=token, raw=True)
    assert status == 200, ('metrics', status)
    values = {}
    for line in body.splitlines():
        if line.startswith('activity_cache_requests_total{'):
            label = re.search(r'result="([^"]+)"', line)
            if label:
                values[label.group(1)] = float(line.rsplit(' ', 1)[1])
        elif line.startswith('activity_hotkey_notifications_total '):
            values['hot_notifications'] = float(line.rsplit(' ', 1)[1])
    return values

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--ports', nargs=2, type=int, default=[8086, 8087])
    parser.add_argument('--phone', default='19900000001')
    parser.add_argument('--manager-id', default='2124871563705589762')
    args = parser.parse_args()
    bases = [f'http://127.0.0.1:{port}' for port in args.ports]
    a, b = bases
    before_stock = ok(a, '/voucher/900001/stock')
    code = ok(a, '/user/code', method='POST', data={'phone': args.phone}, form=True)
    token = ok(a, '/user/login', method='POST', data={'phone': args.phone, 'code': code})
    user = ok(a, '/user/me', token=token)
    assert str(user['id']) == args.manager_id, 'Fixture manager identity mismatch'
    status, _ = request(a, '/activity-admin', method='POST', data={})
    assert status == 401, ('anonymous write was accepted', status)
    now = datetime.now()
    activity_id = ok(a, '/activity-admin', method='POST', token=token, data={
        'shopId': 1, 'title': '缓存联调活动（未开抢）', 'subTitle': '验证热点识别与跨实例缓存更新',
        'rules': '自动化联调测试券，不参与现有抢券测试。', 'payValue': 500, 'actualValue': 1000,
        'stock': 17, 'beginTime': (now + timedelta(hours=1)).strftime('%Y-%m-%d %H:%M:%S'),
        'endTime': (now + timedelta(days=1)).strftime('%Y-%m-%d %H:%M:%S'),
        'allowedLevels': '1, 2', 'minLevel': None})
    report = {'activityId': str(activity_id), 'ports': args.ports, 'initialStock': before_stock,
              'fixtureUserId': args.manager_id, 'status': 'RUNNING'}
    output = ROOT / '.work/activity-cache-live-test.json'
    output.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf8')
    print('Published future test activity', activity_id, flush=True)
    for base in bases:
        assert int(detail(base, activity_id)['version']) == 1
    with ThreadPoolExecutor(max_workers=8) as pool:
        list(pool.map(lambda base: detail(base, activity_id), [a, b] * 48))
    deadline = time.monotonic() + 12
    while time.monotonic() < deadline:
        if all(metrics(base, token).get('hot_notifications', 0) > 0 for base in bases):
            break
        time.sleep(.3)
        for base in bases:
            detail(base, activity_id)
    else:
        raise AssertionError('No real Worker hot-key push on both instances')
    # Force the Redis -> L1 admission after the asynchronous Worker push.
    for base in bases:
        detail(base, activity_id)
    baseline = [metrics(base, token) for base in bases]
    for base in bases:
        for _ in range(40):
            assert int(detail(base, activity_id)['version']) == 1
    warmed = [metrics(base, token) for base in bases]
    for old, new in zip(baseline, warmed):
        assert new.get('local', 0) - old.get('local', 0) >= 40, (old, new)
        assert new.get('database', 0) == old.get('database', 0), (old, new)
    changed_title = '缓存联调活动（版本二）'
    start = time.monotonic()
    version = ok(a, f'/activity-admin/{activity_id}', method='PUT', token=token, data={
        'expectedVersion': 1, 'title': changed_title, 'subTitle': '两个实例应在十秒 TTL 前同步',
        'rules': '仅修改展示信息，库存必须保持 17。', 'payValue': 550, 'actualValue': 1000})
    assert int(version) == 2
    observed = {}
    while time.monotonic() - start < 5:
        for base in bases:
            current = detail(base, activity_id)
            if int(current['version']) == 2 and current['title'] == changed_title:
                observed.setdefault(base, round((time.monotonic() - start) * 1000))
        if len(observed) == 2:
            break
        time.sleep(.05)
    assert len(observed) == 2, ('invalidation did not arrive before L1 TTL', observed)
    status, stale = request(a, f'/activity-admin/{activity_id}', method='PUT', token=token, data={
        'expectedVersion': 1, 'title': '不应写入', 'subTitle': '旧版本请求', 'rules': '',
        'payValue': 500, 'actualValue': 1000})
    assert status == 200 and stale.get('success') is False, ('stale edit accepted', stale)
    assert int(ok(a, f'/voucher/{activity_id}/stock')['stock']) == 17
    after_stock = ok(a, '/voucher/900001/stock')
    assert before_stock == after_stock, ('Original activity changed', before_stock, after_stock)
    report.update(status='PASS', warmMetricsBefore=baseline, warmMetricsAfter=warmed,
                  invalidationObservedMs=observed, staleEditRejected=True, afterStock=after_stock,
                  noCouponsClaimed=True)
    output.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf8')
    print(json.dumps(report, ensure_ascii=False, indent=2), flush=True)

if __name__ == '__main__':
    main()
