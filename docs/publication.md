# 公开仓库发布前核对

## 提交内容

源码、sql、docs、deploy、scripts、前端 public 图片、pom.xml、pnpm-lock.yaml、LICENSE 和 NOTICE 随仓库发布。个人 application.yml、监控密钥、.work、.local、target、node_modules、dist、日志与 IDE 配置由忽略规则排除。

首次初始化 Git 后，检查待提交文件：

```bash
git status --short
git diff --cached --name-only
git diff --cached --check
git ls-files xyqg-core-service/src/main/resources/application.yml
```

最后一条应为空。先确认列表，再提交；不要使用强制添加来绕过个人配置的忽略规则。

## 干净目录验证

在另一个目录克隆，按[首次部署](getting-started.md)创建本地配置、准备空演示库与中间件，再执行根 Maven 测试打包、前端 frozen-lockfile 安装与构建。

原开发机 .work 不属于启动前提。HotKey 部署包用 deploy/hotkey/build-worker.py 重建；监控安装脚本重新生成本地指标凭据。第三方 Maven/pnpm 下载缓存可以复用，项目自身的旧 target/JAR 不作为验证输入。

告警规则需要同时验证语法和行为：

```bash
cd deploy/monitoring
promtool check rules alerts.yml
promtool test rules alerts.test.yml
```

测试覆盖持续高延迟、阈值边界、短时尖峰与其他消费组。Windows 使用 Prometheus 安装目录中的 promtool.exe。

## 分发与运行边界

发布前对待提交源码检查密码、密钥与个人资料。Git 忽略不会自动清除已经被提交的内容。构建分发 JAR 时使用干净 checkout 和模板配置，通过环境变量或外部本地文件提供真实凭据；开发机 target 中可能包含个人 application.yml，不直接作为公开 Release 附件。

保留原有开源声明与 HotKey 来源说明。验证码返回、会员等级切换等为开发演示；容量、强一致性和灾难恢复边界按项目文档说明，不将功能回归写成生产容量结论。
