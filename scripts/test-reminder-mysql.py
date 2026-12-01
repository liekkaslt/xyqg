"""Opt-in MySQL + production monthly routing regression; uses only a newly created random schema.
Requires CREATE/DROP DATABASE privilege and XYQG_MYSQL_CHECK_PASSWORD. Run Maven tests first.
"""
from pathlib import Path
import argparse,os,shutil,subprocess,xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser();parser.add_argument('--host',required=True);parser.add_argument('--port',type=int,default=3306);parser.add_argument('--username',required=True)
args=parser.parse_args()
if 'XYQG_MYSQL_CHECK_PASSWORD' not in os.environ:raise SystemExit('Set XYQG_MYSQL_CHECK_PASSWORD; the password is never passed on the command line.')
report=ROOT/'xyqg-core-service/target/surefire-reports/TEST-org.javaup.reminder.ReminderIntegrationTest.xml'
props={p.attrib['name']:p.attrib.get('value','') for p in ET.parse(report).findall('./properties/property')}
classpath=props.get('surefire.test.class.path') or props['java.class.path']
home=Path(os.environ['JAVA_HOME']) if os.environ.get('JAVA_HOME') else Path(shutil.which('java')).resolve().parent.parent
suffix='.exe' if os.name=='nt' else '';encoding='mbcs' if os.name=='nt' else 'utf-8'
work=ROOT/'.work/reminder-mysql-integration';work.mkdir(parents=True,exist_ok=True)
argfile=work/'run.args'
argfile.write_text('-Dfile.encoding=UTF-8\n-cp\n"'+classpath.replace('\\','/')+'"\norg.javaup.reminder.ReminderMySqlIntegrationHarness\n'+args.host+'\n'+str(args.port)+'\n"'+args.username+'"\n',encoding=encoding)
subprocess.run([str(home/('bin/java'+suffix)),'@'+str(argfile)],check=True,cwd=ROOT,timeout=120)
