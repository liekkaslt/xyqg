HotKey Worker provenance

Worker source: https://github.com/ck-jesse/l2cache/tree/6beaa40237f820a3244f996e4f7b2bf999e1ce98/l2cache-jd-hotkey/jd-hotkey-worker
This distribution contains the JD HotKey Worker (com.jd.platform.hotkey.worker).
The original project is https://gitee.com/jd-platform-opensource/hotkey .

The build script verifies each upstream Git blob and the published jd-hotkey-common 2.0.1 JAR SHA-256.
The local build uses a standalone dependency list, Boot 2.7.18 and Java 8 bytecode, excluding upstream demo controllers.
Hot-key detection is unchanged. TCP delivery now maintains bounded per-application snapshots, serializes registration with live updates, and sends the remaining TTL to new/reconnected clients. The checked-in worker-overlay contains this change and its tests. One checked source patch skips optional dashboard writes when no dashboard is connected. Runtime etcd-java 0.0.24 / Netty 4.1.97 / protobuf 3.25.5 are aligned for compatibility. The application uses its own managed protocol client; it does not embed ClientStarter.

Common JAR SHA-256: 8db958868b48b9fee35485c198c5704cfb5a7b3eb91bb182423fd33fe16a85cc
