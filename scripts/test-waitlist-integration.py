"""Combine real disposable Redis, MyBatis-Plus, Spring transactions and monthly routing without VM writes.
Run mvn package first, then: python scripts/test-waitlist-integration.py --redis-server /path/to/redis-server
The classpath is read from Maven's actual Surefire report; no manually maintained dependency list.
"""
import argparse
from pathlib import Path
import os
import shutil
import socket
import subprocess
import time
import xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser()
parser.add_argument('--redis-server',required=True)
args=parser.parse_args()
report=ROOT/'xyqg-core-service/target/surefire-reports/TEST-org.javaup.seckill.CoreWaitlistTest.xml'
props={p.attrib['name']:p.attrib.get('value','') for p in ET.parse(report).findall('./properties/property')}
classpath=props.get('surefire.test.class.path') or props.get('java.class.path')
if not classpath or 'test-classes' not in classpath:raise SystemExit('Run Maven package to generate the test classpath first.')
java=Path(os.environ['JAVA_HOME'])/'bin/java.exe' if os.name=='nt' and os.environ.get('JAVA_HOME') else shutil.which('java')
if not java:raise SystemExit('Set JAVA_HOME to JDK 17.')
work=ROOT/'.work/waitlist-integration';work.mkdir(parents=True,exist_ok=True)
with socket.socket() as probe:probe.bind(('127.0.0.1',0));port=probe.getsockname()[1]
argfile=work/'java.args'
argfile.write_text('-cp\n"'+classpath.replace('\\','/')+'"\norg.javaup.orders.WaitlistRedisIntegrationHarness\n'+str(port)+'\n',encoding='mbcs' if os.name=='nt' else 'utf-8')
with (work/'redis.log').open('wb') as output:
    process=subprocess.Popen([str(Path(args.redis_server).resolve()),'--bind','127.0.0.1','--port',str(port),'--save','','--appendonly','no'],
            cwd=work,stdout=output,stderr=subprocess.STDOUT,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
    try:
        for _ in range(100):
            try:
                with socket.create_connection(('127.0.0.1',port),timeout=.2) as client:
                    client.sendall(b'*1\r\n$4\r\nPING\r\n')
                    if client.recv(16).startswith(b'+PONG'):break
            except OSError:time.sleep(.05)
        else:raise RuntimeError('Disposable Redis did not start')
        result=subprocess.run([str(java),'@'+str(argfile)],cwd=ROOT,timeout=120)
        raise SystemExit(result.returncode)
    finally:
        process.terminate()
        try:process.wait(timeout=10)
        except subprocess.TimeoutExpired:process.kill();process.wait(timeout=5)
