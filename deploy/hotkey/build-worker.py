"""Prepare and build the pinned JD HotKey Worker independently from the application."""
from pathlib import Path
from urllib.request import urlopen
from concurrent.futures import ThreadPoolExecutor
import argparse,hashlib,json,os,shutil,subprocess
ROOT=Path(__file__).resolve().parents[2]
COMMIT='6beaa40237f820a3244f996e4f7b2bf999e1ce98'
COMMON_SHA='8db958868b48b9fee35485c198c5704cfb5a7b3eb91bb182423fd33fe16a85cc'
WORK=ROOT/'.work/hotkey-worker'
PREFIX='l2cache-jd-hotkey/jd-hotkey-worker/'
def download(url):
    with urlopen(url,timeout=30) as response:return response.read()
def prepare():
    tree=json.loads(download(f'https://api.github.com/repos/ck-jesse/l2cache/git/trees/{COMMIT}?recursive=1'))
    files=[e for e in tree['tree'] if e['path'].startswith(PREFIX) and
           (e['path'].endswith('.java') or e['path'].endswith('.yml')) and not Path(e['path']).name.startswith('Test')]
    def fetch(entry):
        path=WORK/entry['path'][len(PREFIX):]
        data=path.read_bytes() if path.exists() else b''
        digest=lambda b:hashlib.sha1(b'blob '+str(len(b)).encode()+b'\0'+b).hexdigest()
        if digest(data)!=entry['sha']:data=download(f'https://raw.githubusercontent.com/ck-jesse/l2cache/{COMMIT}/'+entry['path'])
        if digest(data)!=entry['sha']:raise RuntimeError('Source hash mismatch: '+entry['path'])
        path.parent.mkdir(parents=True,exist_ok=True);path.write_bytes(data)
    with ThreadPoolExecutor(max_workers=6) as pool:list(pool.map(fetch,files))
    common=ROOT/'.work/jd-hotkey-common.jar'
    if not common.exists() or hashlib.sha256(common.read_bytes()).hexdigest()!=COMMON_SHA:
        common.write_bytes(download('https://repo.maven.apache.org/maven2/io/github/ck-jesse/jd-hotkey-common/2.0.1/jd-hotkey-common-2.0.1.jar'))
    if hashlib.sha256(common.read_bytes()).hexdigest()!=COMMON_SHA:raise RuntimeError('Common JAR checksum mismatch')
    (WORK/'lib').mkdir(parents=True,exist_ok=True)
    shutil.copy2(common,WORK/'lib/jd-hotkey-common-2.0.1.jar')
    shutil.copy2(ROOT/'deploy/hotkey/worker-pom.xml',WORK/'pom.xml')
    for path in WORK.glob('src/main/java/**/Test*.java'):
        if not path.resolve().is_relative_to(WORK.resolve()):raise RuntimeError('Unexpected path')
        path.unlink()
    # Dashboard is optional in this deployment; upstream dereferences a null channel without it.
    dashboard=WORK/'src/main/java/com/jd/platform/hotkey/worker/netty/dashboard/DashboardHolder.java'
    content=dashboard.read_text(encoding='utf8')
    original='        channel.writeAndFlush(MsgBuilder.buildByteBuf(new HotKeyMsg(MessageType.REQUEST_HOT_KEY, message)));'
    replacement='        Channel target = channel;\n        if (target != null && target.isActive()) {\n            target.writeAndFlush(MsgBuilder.buildByteBuf(new HotKeyMsg(MessageType.REQUEST_HOT_KEY, message)));\n        }'
    if original not in content:raise RuntimeError('Pinned optional-dashboard patch no longer matches')
    dashboard.write_text(content.replace(original,replacement),encoding='utf8')
    # Keep client registration and replay serialized with live TCP broadcasts.
    listener=WORK/'src/main/java/com/jd/platform/hotkey/worker/netty/client/ClientChangeListener.java'
    content=listener.read_text(encoding='utf8')
    signature='    public synchronized void newClient(String appName, String ip, ChannelHandlerContext ctx) {'
    if signature not in content:raise RuntimeError('Pinned client registration patch no longer matches')
    replacement=signature+'\n        snapshots.register(appName, ctx, () -> registerClient(appName, ip, ctx));\n    }\n\n    private void registerClient(String appName, String ip, ChannelHandlerContext ctx) {'
    content=content.replace(signature,replacement,1)
    field='    private Logger logger = LoggerFactory.getLogger(getClass());'
    if field not in content:raise RuntimeError('Pinned client field patch no longer matches')
    content=content.replace(field,'    @javax.annotation.Resource\n    private com.jd.platform.hotkey.worker.netty.pusher.HotKeySnapshotStore snapshots;\n\n'+field,1)
    listener.write_text(content,encoding='utf8')
    overlay=ROOT/'deploy/hotkey/worker-overlay'
    for path in overlay.rglob('*.java'):
        dest=WORK/path.relative_to(overlay)
        dest.parent.mkdir(parents=True,exist_ok=True)
        shutil.copy2(path,dest)
    print('Prepared',len(files),'verified source files at',COMMIT)
if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('--maven',required=True);parser.add_argument('--prepare-only',action='store_true')
    args=parser.parse_args();prepare()
    if not args.prepare_only:
        command=[args.maven,'--no-transfer-progress','-f',str(WORK/'pom.xml'),'-Dmaven.repo.local='+str(ROOT/'.work/m2'),'clean','verify']
        subprocess.run(command,check=True)
        out=ROOT/'.work/hotkey-deploy';out.mkdir(parents=True,exist_ok=True)
        jar=WORK/'target/xyqg-hotkey-worker.jar';shutil.copy2(jar,out/jar.name)
        (out/'xyqg-hotkey-worker.jar.sha256').write_bytes((hashlib.sha256(jar.read_bytes()).hexdigest()+'  xyqg-hotkey-worker.jar\n').encode('ascii'))
        shutil.copy2(ROOT/'deploy/hotkey/start-centos7.sh',out/'start-centos7.sh')
        for name in ['README.md','NOTICE.md','upgrade-worker.sh']:
            shutil.copy2(ROOT/'deploy/hotkey'/name,out/name)
        print('Deployable bundle:',out)
