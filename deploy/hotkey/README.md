# HotKey Worker 构建、部署与升级

Worker 接收后端的活动访问计数，识别热点并推送；etcd 保存规则与注册信息。来源、固定提交和覆盖源码见[NOTICE](NOTICE.md)。

部署 JAR 是生成物，不随源码提交。首次克隆需要构建，不依赖原开发机的 .work：

```powershell
python deploy/hotkey/build-worker.py --maven mvn.cmd
```

从项目根目录运行，Windows 的 Maven 未加入 PATH 时传 mvn.cmd 的完整路径；Linux/macOS 使用 --maven mvn。构建过程从固定上游提交取得源码，核验 Git blob 和公共 JAR SHA256，应用 worker-overlay 后构建 Java 8 字节码并输出 .work/hotkey-deploy。

## 首次安装

```powershell
$VmIp = '192.0.2.10' # 替换为实际地址
$VmTarget = "root@$VmIp"
scp -r .\.work\hotkey-deploy "${VmTarget}:/root/"
```

Linux：

```bash
bash /root/hotkey-deploy/start-centos7.sh 实际IP
```

脚本验证 SHA256、Java、内存、地址和端口，部署 etcd 容器 xyqg-hotkey-etcd、专用数据卷及 xyqg-hotkey-worker systemd 服务，安装目录 /opt/xyqg-hotkey。首次新增 etcd 前至少需要 700MiB 可用内存。

Worker TCP 为 11111，健康端口为 9902；etcd 2379 仅本机访问。本开发部署不安装 Dashboard。

## 配置与检查

在忽略的本地 application.yml 配置 activity.cache.hotkey.workers。规则：应用 xyqg-core，键前缀 activity:，窗口 2 秒、达到 20 次识别热点、TTL 60 秒。

```bash
systemctl is-enabled xyqg-hotkey-worker
systemctl is-active xyqg-hotkey-worker
docker inspect --format '{{.Name}} restart={{.HostConfig.RestartPolicy.Name}} status={{.State.Status}}' xyqg-hotkey-etcd
curl --noproxy '*' -fsS http://127.0.0.1:9902/actuator/health
journalctl -u xyqg-hotkey-worker -n 80 --no-pager
```

首次脚本为 etcd 和 Worker 配置自启。启动检查会确认 Worker 注册成功；镜像已下载后自启不依赖外网代理。

## 升级已有 Worker

重建部署包，上传 JAR、校验文件和升级脚本：

```powershell
scp .\.work\hotkey-deploy\xyqg-hotkey-worker.jar .\.work\hotkey-deploy\xyqg-hotkey-worker.jar.sha256 .\.work\hotkey-deploy\upgrade-worker.sh "${VmTarget}:/root/hotkey-deploy/"
```

```bash
bash /root/hotkey-deploy/upgrade-worker.sh
```

脚本保留旧 JAR 后替换、启动检查，失败时回滚。保留 etcd 规则、数据库、Redis、RocketMQ 和自启设置，不重新导入 SQL。

当前覆盖逻辑包含有界热点快照、新实例和重连后的剩余 TTL 恢复、注册与广播串行化，以及可选 Dashboard 的通道检查。验证命令：python scripts/test-hotkey-bootstrap.py --help。探针只使用自己的临时热点键。

下载失败先核对 Docker daemon 代理；校验文件需要 LF 换行。仓库 .gitattributes 与构建脚本已固定脚本、校验文件使用的换行处理。
