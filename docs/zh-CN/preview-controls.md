# 连续预览、分屏和材质

适用于 API 2 修订 6，使用 26.3 的 Ray 资源包。先按[插件资源接入](plugin-resources.md)运行 Workshop。执行 `/machine menu`、`/machine compare`、`/machine grid` 分别看一、二、四幅图。可编译的 [Integration.java](../../examples/machine-plugin/src/main/java/example/workshop/Integration.java) 包含连接、按键和释放代码。纯 Native 包没有标题渲染能力。

## 时钟

蓝图开启 `"menu_clock": true` 并重新生成资源包。用当前世界的 `getGameTime()` 和已编译的 AnimationInfo 调用 `MenuClock.start(action, now)`。把返回值交给 `page.play("working").clock(clock)`。一旦打开，播放期间无须每刻刷新。改速用 `clock.rate(now, MenuClock.Rate.BACK_HALF)`，它先在 now 计算旧相位。跳转用 `seek(now, phase)`，暂停用 PAUSED。保存新时钟，再更新该玩家的句柄。

客户端时钟按 24,000 游戏刻回绕。循环必须覆盖完整动作且每天完整重复整数次，包括负向速度。单次模式仅用于无选区、无自定义视口的主图，全程须短于 23,800 刻，到点由宿主更新为最终固定姿态。可选 `menu_orbit` 用 from、to 和 degrees 让单次模式在区间内环绕。换世界后使用新世界时间重新锚定。宿主始终决定等待点、章节与关闭时机。部分循环、其他周期或不支持时钟的包会返回 `clock_manual_sample`，可在需要时显式 `page.sample(now)`。查看 `render.limitations()`。

一次打开期间播放使用同一标题。修改标题中的相机、动作、锚点、选区或面板会触发原版重开，服务端需保留并校验会话身份。只更新按钮使用已有槽位。不要把连续拖拽或鼠标像素位置当作可用输入。

## 标题编码

| 路径 | 总量和字段 | 限制 |
|---|---|---|
| 普通主图 | RGB 中动作 4 位、偏航 6、俯仰 4、缩放 4、速率 3、自转 1、标记 2 | 偏航步长 5.625°，俯仰 −70° 到 70° 每 10° 一档，缩放每档 1/4 倍频程 |
| 固定主图 | 字距的 1/2048 单位中用奇数标记 10 位相位 | 0 到 1 含端点，四舍五入误差最多 1/2046 |
| 连续主图 | RGB 前缀 110，3 位速率，循环偏移 10 位 | 速率依次为 1、1/4、1/2、2、−1/2、−1、−2、暂停。单次用非零偶数字距和整数 X 编码开始刻，误差最多半刻 |
| 选区或视口 | RGB 21 位加字距 10 位。选区 12、样式 3、颜色或自转 1、动作 4、偏航 5、俯仰 2、缩放 2、姿态 2 | 0 代表不选，1–2047 为位组，最高位标单节点。偏航每 11.25°，俯仰 −20° 至 40° 每 20°，缩放约 0.707、1、1.414、2。姿态为播放或 0、0.5、1 |
| 连续选区或视口 | 前缀 0001，组号 4、样式 3、标志 1、动作 4、偏航 5、俯仰 2、缩放 2、速率 3、偏移 6 | 组号 0–11，偏移误差最多 1/128 周期，暂停 64 档。组合选区或单节点退回手动采样 |
| 视口表 | 整数 X 携带配置索引 4 位和聚焦 3 位。每项 8 个 24 位字，最多 16 项 | 固定颜色为 RGB，背景另带 8 位透明度。材质通过选择已编译资源切换 |

## 视口与相机

`menu_viewports` 的原点是箱子首槽左上，单位为逻辑 GUI 像素。x、y、offset_x、offset_y 为 −128 至 127 的整数，正值向右或向下。width、height 各 8 至 255。clip 为左、上、右、下的非负内裁量，右、下边界不含，裁后必须有面积。padding 为拟合留白。背景可用 transparent 或 #RRGGBB 配 opacity 0–255。auto_fit 默认启用。follow_fixed_scale 在跟随挂点时锁定缩放。标注使用 locator，遮挡和文字避让需由宿主结合 SceneAnnotation.layout 决定。

主页面调用 `left.panels(right)`，最多附加三页。裁后矩形须在 162×90 内且互不相交，按钮另放下排。各页可用同一份几何和不同相机、动作、锚点或配色。每页独立追踪，不能跨页深度合成。相交的机器外壳与齿轮应合成同一蓝图。选中和聚焦可单独用，同时使用时须指向同一选区。关闭聚焦用 `unfocus()`。平滑镜头可用 ModelScene.Camera，手动操作时取消上一次过渡。

## 选区、效果与变体

启用 component_selection。用 `visual_components` 将 uuid:、name:、path: 或 tag: 选择器映射到同一运动骨骼的互斥叶子，使用 `Components.Query.visual("handle")` 查询。最多 11 个组合组、2,047 个可寻址节点。重名用 UUID。修改骨架后先跑编译检查。

视口支持 tint、dim、outline_width 1–4 和 color。实验 effect 可选 none、pulse、flow、hide、emissive、fault、fade、translucent、outside。fault 默认静态，明确设置 allow_flash 才闪烁。动态频率 cycles_per_minute 为 1–90，渐隐或半透明的 surface_alpha 为 0–255。section 使用 axis、at 0–1、keep low 或 high，单平面裁剪不封口。外描边和透明需要额外追踪。无配置的包不编入这段效果代码。

`material_overrides` 按 targets 中的 uuid: 或 name: 指定方块，可设置 color 或 multiply、mix 以及 emission 0–15，保留源纹理 alpha。Native 和 Ray 复用预编译变体。发光材质不会照亮世界。用 [materials.py](../../examples/trail-rover-plugin/materials.py) 在蓝图副本生成可选清单，--effects 开效果库，--lod 开远景车内简化。

ParameterBindings 声明数值范围和单位、布尔量、枚举及完整变体表。每实例创建一次 instance()，每观察者使用 observer()，clear() 恢复继承。数值越界或非有限时拒绝。pose 将数值映射到动作相位，rpm 调整驱动速率，appearance 用于 Native 个人外观，page 生成菜单页。仅同姿态轨道的变体可复用骨骼变化。不同配色会增加包体与镜像展示组，批量设置后统一应用。
