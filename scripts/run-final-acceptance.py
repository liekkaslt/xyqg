"""Bounded real core-pipeline benchmark and fault drills in disposable namespaces only."""
from pathlib import Path
import argparse,os,shutil,subprocess,sys,xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--host',required=True);parser.add_argument('--port',type=int,default=3306);parser.add_argument('--username',required=True)
parser.add_argument('--requests',type=int,default=120);parser.add_argument('--concurrency',default='1,4,8');parser.add_argument('--cleanup',action='store_true')
args=parser.parse_args()
levels=args.concurrency.split(',')
if not 32<=args.requests<=2000 or not 1<=len(levels)<=5 or any(not n.isdigit() or not 1<=int(n)<=16 for n in levels):parser.error('requests 32..2000; 1..5 concurrency levels in 1..16')
if not 1<=args.port<=65535:parser.error('port must be 1..65535')
if not os.environ.get('XYQG_MYSQL_CHECK_PASSWORD'):parser.error('Set XYQG_MYSQL_CHECK_PASSWORD; the password is never placed in command arguments.')
report=ROOT/'xyqg-core-service/target/surefire-reports/TEST-org.javaup.orders.ReplayIntegrationTest.xml'
if not report.exists():parser.error('Run mvn package first to build the test fixture and classpath.')
props={p.attrib['name']:p.attrib.get('value','') for p in ET.parse(report).findall('./properties/property')}
cp=props.get('surefire.test.class.path') or props['java.class.path']
home=Path(os.environ['JAVA_HOME']) if os.environ.get('JAVA_HOME') else Path(shutil.which('java')).resolve().parent.parent
suffix='.exe' if os.name=='nt' else '';work=ROOT/'.work/final-acceptance';work.mkdir(parents=True,exist_ok=True)
classes=work/'classes';classes.mkdir(exist_ok=True);encoding='mbcs' if os.name=='nt' else 'utf-8'
source=ROOT/'xyqg-core-service/src/test/java/org/javaup/orders/FinalAcceptanceHarness.java'
compile_args=work/'compile.args';compile_args.write_text('-encoding\nUTF-8\n-cp\n"'+cp.replace('\\','/')+'"\n-d\n"'+str(classes).replace('\\','/')+'"\n"'+str(source).replace('\\','/')+'"\n',encoding=encoding)
subprocess.run([str(home/('bin/javac'+suffix)),'@'+str(compile_args)],cwd=ROOT,check=True,timeout=60,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
runtime=work/'run.args';runtime.write_text('-Dfile.encoding=UTF-8\n-cp\n"'+(str(classes)+os.pathsep+cp).replace('\\','/')+'"\norg.javaup.orders.FinalAcceptanceHarness\n'+args.host+'\n'+str(args.port)+'\n"'+args.username+'"\n'+('--cleanup\n' if args.cleanup else ''),encoding=encoding)
env=os.environ.copy();env['XYQG_BENCH_REQUESTS']=str(args.requests);env['XYQG_BENCH_CONCURRENCY']=args.concurrency
process=subprocess.Popen([str(home/('bin/java'+suffix)),'@'+str(runtime)],cwd=ROOT,env=env,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
(work/'java.pid').write_text(str(process.pid),encoding='ascii')
for line in iter(process.stdout.readline,b''):sys.stdout.buffer.write(line);sys.stdout.buffer.flush()
raise SystemExit(process.wait())
