# 复用同一台测试服

[English](../en/qa.md) · [构建](building.md) · [原版客户端测试台](../../tools/client/README.md) · [配置](configuration.md)

[qa.py](../../tools/qa.py) 只管理仓库里的 `qa/server/`。测试服监听 `127.0.0.1:29731`，下载地址为 `http://127.0.0.1:29732/ModelCore.zip`。离线模式只供本机使用，白名单为 AuditA 和 AuditB。不要暴露端口，也不要把这里的配置带到正式服。

## 首次准备

准备 JDK 25、Python 3.12 和[首次运行](getting-started.md)生成的 26.3 插件及五件制品。仅第一次导入需要指定已接受 EULA 的独立测试发行版。把示例路径换成包含 `paper.jar`、`eula.txt` 和运行库的目录。若已有完整服务端类路径，追加 `--classpath 路径`，文件每行写一个本地 JAR 的绝对路径，主程序在第一行。初始化只导入发行版和已有 EULA，保留来源目录的插件、玩家与存档。

```powershell
python -B tools/qa.py init --server C:/QA/paper --version 26.3
python -B tools/qa.py deploy --pack build/fox-demo
python -B tools/qa.py serve
```

已有受管测试服只需在停服时按需执行 `deploy`，随后执行 `serve`。省略 `--pack` 只换插件。指定包时需要同一次构建的五个文件。首次没有主配置时会启用转换并指向回环下载地址，已有配置原样保留。重编译还需要将源模型放到实际工程路径。

## 操作与证据

保留第一个终端运行。等 `qa/server/console.log` 报告 `Done` 和目录校验成功，再从另一终端执行下列命令。先按[环境准备](../../tools/client/README.md)配置本机 26.3 客户端。

```powershell
python -B tools/qa.py status
python -B tools/qa.py command "mcore admin paths"
python -B tools/qa.py command "mcore admin status rendering"
python -B tools/client/run.py --server A --script tools/client/qa-preview.json --output build/qa-preview
python -B tools/qa.py stop
```

[联机脚本](../../tools/client/qa-preview.json)使用普通玩家权限，需要混合包包含 `trail_rover` 和 `post_fox`。单人测试和观察者 A 共用 `qa/client/`。只在同时需要第二名观察者时使用 `--server B` 和 `qa/client-b/`。每份客户端配置有独占锁。结果目录只放数据和截图，重用同名文件会覆盖。重启前另存需要的 `console.log`。

`command` 表示已提交命令，执行是否成功要核对聊天或服务端回执。`state` 返回当前屏幕、显示实体数、已选资源包和实际分辨率。对照 `results.json`、`client.log` 与截图。首次下载可能出现缓存文件缺失或摘要不符的警告，严格脚本仍会失败。保留原结果并检查下载包 SHA-1、已选的 `server/` 包和画面。

## 只重置存档

普通重启直接复用存档。需要干净世界时，先正常停服，再执行以下命令。

```powershell
python -B tools/qa.py reset-world
python -B tools/qa.py serve
```

只删除受管 `qa_world`、`qa_world_nether` 和 `qa_world_the_end`，保留插件、配置、运行库和下载缓存。遇到占用、运行标记、非预期世界名或路径链接会拒绝删除。若异常中断遗留 `run.json`，先核对 PID、端口和日志，确认进程已经结束再处理标记。切换到 `--version 1.21.11` 前，先导入对应运行库、重置存档并部署匹配的插件与 Native-only 制品。普通 `serve` 不改配置。切换前在 `settings/pack.yml` 或旧版主配置设置 `converter.target: "1.21.11"` 和 `converter.profile: native-only`，检查主配置有没有覆盖对应键。部署时用 `--plugin plugin/build/paper-1.21.11/libs/ModelCore.jar`。切回 26.3 时恢复匹配的目标、配置、插件和制品。客户端测试台仅用于 26.3。

[Actor 探针](animation-runtime.md)会独占同一台测试服、重置测试存档、临时安装示例，停服后恢复原插件、主配置和部署文件。探针有独立控制台。下例使用该页构建的 Signal 工程。

```powershell
python -B tools/runtime_probe.py --version 26.3 --transport packet --pack build/actor-demo/actor --java "$env:JAVA_HOME/bin/java.exe"
```

[生命周期回归](../../tests/test_qa_workspace.py)使用临时文件夹与标记验证互斥、目录边界、版本保护和异常恢复，不额外启动游戏服务端。
