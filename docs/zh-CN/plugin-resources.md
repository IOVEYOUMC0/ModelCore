# 第一个机器插件

[English](../en/plugin-resources.md) · [API](plugin-api.md) · [可独立编译的工程](../../examples/machine-plugin)

在项目根目录用 JDK 25 构建。默认只写本机的 `build/local-maven`。如需更换仓库，两条命令都加 `-PmodelCoreRepository=<绝对路径>`。

```powershell
.\gradlew.bat :modelcore-plugin:jar :modelcore-composer:publishLibraryPublicationToQaRepository :modelcore-api:publishLibraryPublicationToQaRepository
.\gradlew.bat -p examples/machine-plugin jar
```

将 `plugin/build/libs/ModelCore.jar` 和 `examples/machine-plugin/build/libs/Workshop.jar` 放入 Paper 26.3 的插件目录。示例的 Gradle 编译依赖是 `lab.modelcore:modelcore-api:2.6.0` 和 Paper API，均为 `compileOnly`。Composer 通过公开依赖解析。无需在服务器上单装 API。示例默认 `depend: [ModelCore]`，第二条命令加 `-Poptional` 可构建软依赖版。缺少依赖时只有提示，直到重启。早期 2.x 插件应先用[版本探针](plugin-api.md)。

在 ModelCore 的 `config.yml` 启用 `converter.enabled`、`modules.api`、`modules.preview` 和 `modules.world-displays`。在 `settings/pack.yml` 选择 26.3 和 `mixed`，将 `converter.resource-pack.url` 指向提供生成包的 HTTP(S) 服务。可用 `?sha1={sha1}` 标识版本，HTTP 服务需能处理查询参数。空 URL 时由合包方按实收哈希调用 `confirmPack`。测试玩家需要 `modelcore.preview` 和 `workshop.use`。

## 资源与部署

在插件启用时注册。示例的[接入类](../../examples/machine-plugin/src/main/java/example/workshop/Integration.java)还会读取可选的 `plugins/Workshop/extra/models/`，命名空间为 `local`。

```java
var api = getServer().getServicesManager().load(ModelCoreService.class);
if (api == null || api.apiVersion() != 2 || api.apiRevision() < 6
        || !api.features().contains(ModelCoreService.Feature.PLUGIN_RESOURCES)) return;
var source = api.registerResources(this, ModelResources.Source.jar("workshop", "modelcore", "1"));
source.requestBuild();
```

将 `.bbmodel` 或成组的 `.geo.json`、`.png`、`.animation.json` 和 `.ui.json` 放在 `src/main/resources/modelcore/models/`。目录根相对插件数据目录，JAR 根相对插件包。键为命名空间加文件主名。原有单名 ID 可继续使用。依赖其他来源时在声明上调用 `requires("other")`，并在根下的 `model-resources.json` 中按[变体规则](scene-assets.md)引用。显式 models 表会取代来源内的自动发现。通过 `document("scenes/press.json")` 读取发布后的 UTF-8 文本。文件本身不会执行脚本。

同一所有者重复注册相同声明会拿到同一句柄。命名空间有冲突时默认拒绝，明确接管才使用 `replacing()`。注册仅进入待构建状态，一次 `requestBuild()` 合并当时所有来源。也可让管理员执行 `/mcore pack build`。验证或编译失败时查看 `state().diagnostic()`，上一次成功的包仍保留。没有常驻目录轮询，编辑文件后需重新请求构建。撤回句柄会让依赖它的来源一并失效，下次重建时才更新 ZIP。不会删除来源目录。

## 第一张菜单与第一台机器

先用 `/machine status` 分开检查来源及玩家加载状态。`PUBLISHED` 只表示服务端已发布。`menuAvailability` 可区分模块关闭、离线、拒绝访问、缺少模型、等待资源包和后端不支持。打开时还会复核所有卡片和权限。

- `/machine menu` 打开独立的六行箱子。底行选择齿轮、外壳，控制播放、旋转、缩放、切灯，最后一格关闭。重复选择同一部件清除高亮。
- `/machine world` 在前方放置机器。`/machine attach` 将它放到玩家上方。使用 `pause`、`resume`、`pose`、`light` 操作世界展示。`/machine stop` 释放展示，不删除宿主。
- 仅在 Paper 主线程修改资源、菜单和展示。每次由工厂创建全新的私有 54 槽箱子，标题使用 `render.title()`。受保护菜单在下一 tick 按序消费最多 32 个按钮，关闭优先。默认锁定背包，`LOCAL_ONLY` 允许背包内移动。页面更新成功时保留 `ReadOnlyMenu`，底层箱子可能替换。自管的 `MenuPreview.update` 则应保存返回的新句柄。
- 退出、插件停用时关闭自己持有的句柄。资源代次变化后检查 `isOpen()` 和 `isAlive()`，失效时按新目录重新创建。重复关闭安全。
