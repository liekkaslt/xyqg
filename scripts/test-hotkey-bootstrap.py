"""Verify a running Worker's startup/reconnect snapshots using transient keys only."""
import argparse,json,socket,time,uuid
from pathlib import Path
DELIMITER=b'$(* *)$'
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--host',default='192.168.182.101');parser.add_argument('--port',type=int,default=11111)
parser.add_argument('--key',default=None);parser.add_argument('--output',default='.work/hotkey-bootstrap-verified.json')
args=parser.parse_args();key=args.key or 'activity:bootstrap-test-'+uuid.uuid4().hex

def send(sock,kind,body):
    sock.sendall(json.dumps({'magicNumber':0,'appName':'xyqg-core','messageType':kind,'body':body}).encode()+DELIMITER)

def connect():
    sock=socket.create_connection((args.host,args.port),timeout=3);sock.settimeout(.2)
    send(sock,'APP_NAME','xyqg-core');return sock

def receive(sock,key,timeout=4):
    pending=b'';until=time.monotonic()+timeout
    while time.monotonic()<until:
        try:
            chunk=sock.recv(65536)
            if not chunk:break
            pending+=chunk
        except socket.timeout:continue
        while DELIMITER in pending:
            frame,pending=pending.split(DELIMITER,1);message=json.loads(frame)
            if message.get('messageType')=='RESPONSE_NEW_KEY':
                body=json.loads(message['body'])
                if body.get('key')==key and not body.get('remove'):return body
    raise AssertionError('No existing hot-key snapshot on a newly connected client')

with connect() as a:
    # A rerun against the same key may already receive the snapshot during registration.
    item={'id':uuid.uuid4().hex,'key':key,'count':30,'createTime':int(time.time()*1000),'appName':'xyqg-core','keyType':'REDIS_KEY','remove':False}
    send(a,'REQUEST_NEW_KEY',json.dumps([item]));first=receive(a,key)
    assert first.get('ttlMillis',0)>0,'Worker does not yet provide remaining-TTL snapshots'
    time.sleep(.06)
    with connect() as b:
        snapshot=receive(b,key) # No key reports at all from B.
        assert 0<snapshot['ttlMillis']<first['ttlMillis'],(first,snapshot)
    time.sleep(.06)
    with connect() as reconnected:
        replay=receive(reconnected,key)
        assert 0<replay['ttlMillis']<snapshot['ttlMillis'],(snapshot,replay)
result={'status':'PASS','worker':f'{args.host}:{args.port}','key':key,
        'initialTtlMillis':first['ttlMillis'],'newClientTtlMillis':snapshot['ttlMillis'],
        'reconnectTtlMillis':replay['ttlMillis'],'noReportsFromLateClients':True,'noCouponsClaimed':True}
output=Path(args.output);output.parent.mkdir(parents=True,exist_ok=True)
output.write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf8')
print(json.dumps(result,ensure_ascii=False,indent=2))
