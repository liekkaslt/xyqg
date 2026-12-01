"""Own Redis + H2/MP transactions + two SSE hubs. Run Maven package first; never writes VM data."""
from pathlib import Path
import argparse,os,shutil,socket,subprocess,time,xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser();parser.add_argument('--redis-server',required=True);args=parser.parse_args()
report=ROOT/'xyqg-core-service/target/surefire-reports/TEST-org.javaup.reminder.ReminderIntegrationTest.xml'
props={p.attrib['name']:p.attrib.get('value','') for p in ET.parse(report).findall('./properties/property')}
classpath=props.get('surefire.test.class.path') or props['java.class.path']
home=Path(os.environ['JAVA_HOME']) if os.environ.get('JAVA_HOME') else Path(shutil.which('java')).resolve().parent.parent
suffix='.exe' if os.name=='nt' else '';work=ROOT/'.work/reminder-integration';work.mkdir(parents=True,exist_ok=True)
encoding='mbcs' if os.name=='nt' else 'utf-8';classes=work/'classes';classes.mkdir(exist_ok=True)
source=ROOT/'xyqg-core-service/src/test/java/org/javaup/reminder/ReminderRedisIntegrationHarness.java'
compile_args=work/'compile.args'
compile_args.write_text('-encoding\nUTF-8\n-cp\n"'+classpath.replace('\\','/')+'"\n-d\n"'+str(classes).replace('\\','/')+'"\n"'+str(source).replace('\\','/')+'"\n',encoding=encoding)
subprocess.run([str(home/('bin/javac'+suffix)),'@'+str(compile_args)],check=True,cwd=ROOT,timeout=60)
with socket.socket() as probe:probe.bind(('127.0.0.1',0));port=probe.getsockname()[1]
argfile=work/'run.args';argfile.write_text('-cp\n"'+(str(classes)+os.pathsep+classpath).replace('\\','/')+'"\norg.javaup.reminder.ReminderRedisIntegrationHarness\n'+str(port)+'\n',encoding=encoding)
with (work/'redis.log').open('wb') as output:
 process=subprocess.Popen([str(Path(args.redis_server).resolve()),'--bind','127.0.0.1','--port',str(port),'--save','','--appendonly','no'],cwd=work,stdout=output,stderr=subprocess.STDOUT,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
 try:
  for _ in range(100):
   try:
    with socket.create_connection(('127.0.0.1',port),timeout=.2) as client:
     client.sendall(b'*1\r\n$4\r\nPING\r\n')
     if client.recv(16).startswith(b'+PONG'):break
   except OSError:time.sleep(.05)
  else:raise RuntimeError('Disposable Redis failed to start')
  result=subprocess.run([str(home/('bin/java'+suffix)),'@'+str(argfile)],cwd=ROOT,timeout=90)
  raise SystemExit(result.returncode)
 finally:process.terminate();process.wait(timeout=10)
