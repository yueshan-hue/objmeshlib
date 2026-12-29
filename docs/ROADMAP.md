# ObjMeshLib 路线图

> 定位：**公开前置库**（CurseForge / Modrinth 分发，被其他模组 `required` 依赖）。
> 因此判断功能优先级的标准是「**能否降低使用方接入成本 / 扩大可覆盖的模型来源**」，
> 而不是功能数量。库的既有边界不变：只被依赖、不主动注册内容、**生产包提供预览面板，不注册聊天命令**、
> 不依赖 Geckolib（1.4.0 起另有 dev-only `/objpreview` 聊天命令；O 键游戏内操控界面与本机回环网页预览面板
> dev 与生产包均可用，网页仅 `127.0.0.1` + 随机令牌，可关闭，见 §1.6）。

本文档记录 1.2.0 之后三个版本的规划。每项都标注**代码级现状依据**，避免按想象排工作量。

---

## 现状基线（1.2.0，已核实）

| 能力 | 状态 | 依据 |
|---|---|---|
| OBJ/MTL、`.bbmodel`、`.geo.json`、原版 `.json` 四格式几何 | ✅ | `internal/load/*FormatParser` 按后缀分派 |
| `.bbmodel` 内嵌骨骼动画（`animations[].animators`） | ✅ 已游戏内验收 | `BbAnimationLoader`（791 行）→ `ObjGeometry.embeddedAnimation()` |
| 自定义动画 JSON（独立文件） | ✅ | `AnimationJsonLoader`（504 行，自家 `format_version: 1`） |
| 播放控制：切换/淡入淡出/变速/跳帧/暂停/播完定格/帧内插值 | ✅ | `AnimationPlayer`、`ObjInstance.play/stop/setSpeed/setTime` |
| `.geo.json` 顶点→骨骼刚性绑定 | ✅ **已存在** | `GeoJsonParser:281` 把 `boneName` 写进 `RawFace` |
| `.geo.json` 的**动画**（骨架 + 配对 `.animation.json`） | ✅ 已游戏内取证 | `GeoJsonParser.buildSkeleton` + `internal/anim/GeoAnimationLoader` |
| 原版 `.json` 的**动画** | ✅ | 每 `elements[]` → 合成骨骼挂 `root`；内嵌 `objmeshlib:animation` / `objmeshlib_animation` |
| 实体渲染桥 | ✅ 1.4.0 补回（护甲走它的钩子，不恢复配置驱动老路） | `api/render/ObjLivingEntityRenderer`，游戏内 A/B 取证见 §1.3 |
| 方块声明式通路（`blockstates/*.json`） | ✅ | `assets/<ns>/objmeshlib/blockstates/*.json` + `ObjBlockMeshes.bind` + `ObjBlockEntityRenderer`；`when` 支持原版 OR/AND |

### 两处对早期设想的修正

1. **不存在「源文件编码不一致」问题。** 早前用 `Get-Content` 看到 `GeoJsonParser` 等类注释乱码，
   实为 PowerShell 5.1 按 GBK 代码页解码 UTF-8 的**显示层假象**；用文件读取工具直读同一位置中文正常。
   原拟列入的「编码审计」任务作废。
2. **「补速度/循环/淡入淡出」不需要做。** `AnimationPlayer` 已有 `speed`、`fadeSeconds`、
   `loop`（读自剪辑）、`setTime` 跳帧、`finished` 定格、`poseInterpolated` 帧内插值。
   播放侧的真实缺口只有**多层叠加**与**播完回调**。

---

## 版本 1.3.0 —— 动画闭环 · GeckoLib 兼容

**目标**：只有导出件（`.geo.json` + `.animation.json` + 外置 PNG）的 GeoLib 用户，
不重写模型、不引 Geckolib，就能在本库上播动画。这是公开库里最大的潜在受众。

### 核心设计决策：骨架与剪辑的交叉绑定

GeckoLib 把骨架放在 `.geo.json` 的 `bones[]`、把关键帧放在 `.animation.json`，
而本库 `AnimationResource` 构造要求自带 `Skeleton`。因此必须选定绑定形态：

**采用方案：几何侧产出骨架，动画侧按名解析。**

- `GeoJsonParser` 从 `bones[]` 的 `name`/`parent`/`pivot`/`rotation` 建 `Skeleton`，
  经 `BbModelParser.build(..., embeddedAnimation)` 通道挂到 `ObjGeometry`；
- 新增 GeckoLib 动画解析器，只产出剪辑，骨骼名与几何骨架求交集，
  **交不上的骨骼记 warn 并跳过**（不抛异常，遵循「单文件失败不拖崩整次重载」）；
- 使用方面向的入口保持一个配对注册，避免手动传骨架：
  `ObjMeshLib.register(modelId, animationId)`（几何 id + 动画 id 成对）。

理由：不破坏 `AnimationResource` 既有契约（自家动画 JSON 仍可自带 skeleton）；
且几何与动画分离本就是 GeoLib 的文件布局，强行合并反而要求使用方预处理资源。

### 任务拆分

| # | 任务 | 判据（怎样算完成） |
|---|---|---|
| 1 | `GeoJsonParser` 产出 `Skeleton` | 真实 geo 件解析出的骨骼数 == 文件 `bones[]` 条目数；父子层级与 `parent` 一致；满足 `Skeleton.Builder` 的「先父后子」约束 |
| 2 | 新增 GeckoLib `.animation.json` 解析器 | `loop`/`animation_length`/`bones.<名>.rotation|position|scale` 逐通道成 `BoneTrack`；关键帧步长（`"0.0"`、`"1.5"`）正确换算时间；未知通道告警带文件名与通道名 |
| 3 | 配对注册入口 `register(modelId, animationId)` | 使用方一行接入；重载（F3+T）后动画换代能自动接回当前剪辑与时间点 |
| 4 | 后缀分派补 `.animation.json` | 与既有 `IModelParser` SPI 一致，不改库核心即可被覆盖 |
| 5 | 静默降级显性化 | `BbAnimationLoader` 忽略通道由 `debug` 升为 `warn` 且带来源 id；漏配骨骼不再无声无息 |
| 6 | 原版 `.json` 的 `rotation.rescale` | 22.5°/45° 旋转件不再被轴向拉伸；有对照截图 |
| 7 | 多层叠加（additive / 覆盖层） | `AnimationPlayer` 支持 base + overlay 两条剪辑混合；待机+攻击可叠加 |
| 8 | 播完回调 | 单次剪辑播完触发监听，供使用方接连招/收尾逻辑 |

> 1–5 是「GeoLib 能播动画」的最小闭环；6–8 可独立推进，不阻塞发布。

### 1.3.0 实施结果（已核实）

任务 1–6 已完成并在 dev 客户端取证；任务 7（多层叠加）、8（播完回调）已在后续完成（见文末「完成记录」）。

#### 与规划的三处偏离（按实际实现回写，不是按文档补洞）

1. **任务 4「与既有 `IModelParser` SPI 一致」没有照做。** 动画侧新建的是**内部**
   `net.objmeshlib.internal.anim.AnimationFormat` 链（`@ApiStatus.Internal`）：
   `builtIn()` 顺序为 `GeoAnimationFormat`（认 `.animation.json` 后缀）→ `CustomAnimationFormat`
   （恒真，兜底自家格式）。与 `IModelParser` 的区别是它不对使用方开放，且加载环境
   `AnimationFormat.Source` 除资源读取外还要能提供「配对几何的骨架」——动画产物必须
   自带 `Skeleton`，而 GeoLib 的骨架在几何文件里，这个依赖塞不进 `IModelParser` 的签名。
   结论：新增动画格式目前仍需改库，等真有外部格式需求再提公开 SPI，避免过早固化契约。
2. **入口不叫 `register(modelId, animationId)`。** 实际是
   `ObjMeshLib.registerAnimation(ResourceLocation animationId, @Nullable ResourceLocation modelId)`
   （**动画 id 在前**，与既有 `registerAnimation(id)` 同族，读起来是「注册这个动画，骨架去这个几何拿」），
   `modelId` 为 `null` 表示动画文件自带骨架。`ObjMeshManager` 侧做成 **`default` 方法**并回落到
   单参重载：既有实现类（含使用方的自定义 manager）不必因新增重载而破编译。
3. **真实导出件的形态与规划假设不同。** 按 `actor_animation:1.8.0` schema 与 Blockbench
   导出器双重核实后，微软文档里根本没有 `vector` 包装：关键帧普遍写成
   `{"post": [...], "pre": [...], "lerp_mode": "catmullrom"}`，且 `post` 就是本帧取值
   （`compileBedrockKeyframe()` 在 `include_pre` 关闭时写 `post: getArray(0)`）；
   另有 GeckoLib 插件形态的 `{"vector": [...], "lerp": bool}`、Molang 字符串分量、
   `loop: "hold_on_last_frame"`。解析器据此实现为：三种包装都吃、`pre`/`post` 同时存在时
   取 `post` 并**每次重载一条带来源 id 的 warn**、`lerp_mode` 映射到已有的 `CATMULL_ROM`、
   Molang 分量部分可拆则其余照用、整帧都是表达式则丢帧（沿用绑定姿态，避免 `scale` 写 0
   把骨骼压成一点）。另外骨架是挂在 `ObjGeometry.embeddedAnimation()` 上的，
   **`hasAnimation()` 仍为 `false`**（几何文件里没有剪辑），实例必须
   `ObjInstance.of(meshId, animId)` 显式配对才会播——这点与「内嵌动画」的语义要分清。

#### 取证过程暴露并修掉的两个真实缺陷

- **库侧**：`AnimationPlayer.poseInterpolated(partial)` 曾拿 `previousTime`（剪辑切换时刻）
  当帧内插值起点，于是渲染时间被拉回 `lerp(切换时刻, 当前, partial)`——剪辑从头单播时
  表现为每过一刻就往回跳，越到后段越离谱。已新增独立状态 `lastFrameTime`（上一次
  `update` 的时间，`play`/`setTime`/`stop`/`pause`/定格处一并同步）。
- **示例侧**：`AaaClient` 把「游戏刻 + 帧内比例」的差分直接当秒传进 `ObjInstance.update()`，
  动画以 20 倍速跑完并定格（日志里 `t=59.90`、`t=353.41` 即证据）。已改为 `/20.0` 换算成秒。

#### 验收记录（`examples/aaa`，`.ref/aaa-run7.log`）

样本用**真实导出件**（`E:\BR_RP` 的 `coffin.geo.json` + `coffin.animation.json`、
`chest_entity.animation.json`），拷进示例资源后由 `AaaDevProbe` 取证：

| 相位（`pause()` + `setTime()` 定格） | 手算值（对 JSON 关键帧线性插值） | 实测 `lid` 骨骼 |
|---|---|---|
| open 0.60s | rot `(0,0,0)` pos `(-0.44,0.18,0)` | 一致 |
| open 1.05s | rot `(0,0,-0.91)` pos `(-12.71,-0.02,0)` | 一致 |
| open 1.50s（末帧） | rot `(0,0,-50)` pos `(3,-19,0)` | 一致 |
| close 0.50s | rot `(0,0,-0.12)` pos `(0,0.50,0)` | 一致 |
| close 1.00s | rot/pos 全 0 | 一致 |

其余命中项：`coffinGeo bones=9`（== `bones[]` 条目数）、`hasAnim=false`、
open `keys=9 dur=1.50 loop=false` / close `keys=8 dur=1.00`；chest 的乱序关键帧
（`7200` 写在最前）收敛为 4 帧、`dur=7200.00`，短名 `opening`/`closing` 与全名同时可取；
`failed=[]`；实时推进 `t=0.59`（非 20 倍速）。截图：
`examples/aaa/run/screenshots/aaa_geo_{p060,p105,p150,c050,close}.png`。

#### 坐标惯例定案（原「左右未定案」，已用成对导出件实证）

拿本机一处**同目录成对**的真实资产做对照——Blockbench 源工程 `.bbmodel` 与它的导出件
`geo.json` / `animation.json`（`E:\未上色的模型\_github上传工作区\ra3-bbmodel-20261027\ra3盟军\步兵\工程师\版本\…`，
工程里带 `geckolib_modid: "ra3"` / `geckolib_model_type: "Entity"`，即 **GeckoLib Java 导出件**）：

| 对照面 | Blockbench 源工程 | 导出件 | 判定 |
|---|---|---|---|
| cube 坐标 | `from/to` 14 个 | `origin/size` 14 个 | **X 取反 14/14**（另版 20/20）命中；Z 镜像在左右对称样本上 **0/13**，排除 |
| 包围盒 X | `[-8.25, 10]` | `[-10, 8.25]` | 恰好互为相反数 |
| 骨骼锚点 | `left_arm` origin x=**-6.25** | `left_arm` pivot x=**+6.25** | 取反；`right_arm` 同理反向；**骨骼名随几何走，不换名** |
| Y / Z | 不动 | 不动 | `head` z=-5、`tail` z=+9 两边一致 |
| 动画旋转 | `body` 关键帧 Y = `+0.207/+0.4/+0.8` | 同帧 Y = `-0.207/-0.4/-0.8` | X 分量不变、Y/Z 取反——正是绕 X 镜像的旋转分量变换 |
| 时长 / loop | `length 2.4`、`loop: "loop"` | `animation_length 2.4`、`loop: true` | 布尔形态 `boolLoop` 已支持 |

**结论：不需要在本库补 X 取反。** 几何、骨架、动画三者在导出件里同处**同一个已镜像的数值
空间**，本库三条通路一律原样取值 ⇒ 与 GeckoLib 读同一份文件等价（这才是不依赖 GeckoLib 做
兼容的正确含义）。副作用是：同一个资产走 `.bbmodel` 与走 `.geo.json` 会得到**左右相反**的成品，
这是导出器的既有行为而非解析缺陷——核对 geo 成品的视觉基准只能是 GeckoLib 的渲染，
**不能拿 Blockbench 视口当基准**（会误判成镜像 bug）。已写进 `接入教程.md` §7.1。

附带发现（资产侧，非缺陷）：真实导出件里存在整条 `scale` 通道写成 `[0,0,0]` 的骨骼
（Blockbench 侧 `data_points` 同样是 0），本库按原样取值会把该骨骼压成一点。已在教程提醒。

复现脚本（`.ref/geopair.ps1` 对撞立方体坐标、`.ref/geoanim3.ps1` 对撞关键帧数值，
路径清单走 `.ref/geopair.paths.txt` 以免中文字面量进脚本）。

**未竟项**：与 Blockbench 视口的逐像素对照仍没做成，但**根因不是「Blockbench 没开」**：
`%APPDATA%\Blockbench\plugins\blockbench-mcp-plugin.js` 是个一行加载壳，指向
`E:/blockbench插件/blockbench-mcp-plugin-1.5.0/lib/mcp.js`，而该目录已被删除——插件启动即抛，
3000 端口永不监听。本机现状：Blockbench 5.2.4 在 `E:\blockbench\Blockbench.exe`，
插件本体已升级到 `E:\blockbench-mcp-plugin-1.10.1\blockbench-mcp-plugin-1.10.1\lib\mcp.js`。
把那一行改指 1.10.1、启动 Blockbench、再在 IDE 的 MCP 设置里重连 `blockbench` 即可跑通；
由于惯例已由上表实证，此项降级为「可选的视觉抽查」，见 1.4.0。

#### 发布记录（v1.3.0）

源码提交 `e0186e9`（annotated tag `v1.3.0` 只指这一件），其后的文档提交 `a6aee96` /
`c73d7bb` 不会移动 tag。发布四件资产：`jar` / `-sources.jar` / **`-javadoc.jar`**（本版起补上，
`Xdoclint:all,-missing` + `options.links` 置空保持离线，零错误）/ `.zip`（三件 jar + README +
接入教程 + INSTALL.txt，**不含 ROADMAP**）。`/releases/latest` 已指向 v1.3.0。

注：构建产物里的 `objmeshlib-<ver>-javadoc.jar` 含 `internal` 包页面（javadoc 整个 sourceSet），
暂时不筛——筛包会顺带屏蔽掉 `@ApiStatus.Internal` 那个可搜索的警示。

### 验收样本要求

必须用**真实导出件**在游戏内比对，禁止凭文档推断轴向/UV/旋转顺序（既有教训）。
截图取证走 `RenderGuiEvent.Post` 时机（见 `接入教程.md` FAQ Q13），不要用
`RenderLevelStageEvent.AFTER_PARTICLES`——那个时机没有手持层，会得出假阴性。

---

## 版本 1.4.0 —— 实体桥 + 方块声明式通路

这一版开始动**对外 API 面**，一旦发布就要长期兼容，故置于 GeoLib 动画（纯增量）之后。

### 1. 实体渲染桥 `ObjLivingEntityRenderer` —— 已完成

- 提供 LivingEntity 渲染基类，接管模型矩阵与提交，跟随原版旋转/蹲伏等由钩子可选覆写；
- 硬约束（已核实，勿凭经验猜）：
  - 21.1.265 **不存在** 21.2+ 的 `RenderPipeline` / `RenderTypeProvider`；
    只能复用原版实体着色器与 `RenderType`，自定义图层走 `RegisterNamedRenderTypesEvent`；
  - 实体系 `RenderType` 一律绑 `DefaultVertexFormat.NEW_ENTITY` 且 mode 为 `QUADS`，
    写三角形必须补退化第四顶点；
  - `BakedModel.applyTransform` 属 21.2+，本版本取变换只能用已 deprecated 的 `getTransforms()`。
- **护甲作为实体桥的特例**复用同一基类，**不恢复** 1.2.0 删掉的 `objmeshlib_attachments.json`
  配置驱动与编辑器 GUI 那条老路（维护成本已被实际删除证明）。

#### 1.1 本轮已从 21.1 真实源码核清的事实（`.ref/getentity.ps1` 从 ModDevGradle 的
`sourcesAndCompiledWithNeoForge_*_output.jar` 抽取到 `.ref/mc`，不是凭记忆写的）

| 事实 | 出处 | 对本项的影响 |
|---|---|---|
| 21.1 的 `LivingEntityRenderer<T, M extends EntityModel<T>>` **没有 `EntityRenderState` 拆分**（`render` 直接读 entity） | `LivingEntityRenderer#render` 入参就是 `T entity` | 不必做 21.2 那套 state 提取；也**不能**照 21.2+ 的教程写 |
| 阴影由 `EntityRenderDispatcher` 画，它只读 `renderer.getShadowRadius(entity)` 与 `renderer.shadowStrength` | `EntityRenderDispatcher` L165-171 | **无需自己画阴影**，也不继承 `LivingEntityRenderer` 就能拿到 |
| 命名牌、牵绳在 `EntityRenderer#render` 里（含 Neo 的 `RenderNameTagEvent`） | `EntityRenderer` L89-103 | 末尾调一次 `super.render(...)` 即可，不必重写标签逻辑 |
| `RenderLivingEvent.Pre/Post` 只在 `LivingEntityRenderer` 里 post | `LivingEntityRenderer` L53 / L139 | 走 GeckoLib 那条「继 `EntityRenderer`」的路，**本库实体上的 `RenderLivingEvent` 不会触发**；要写进教程，指使用方改用本库钩子 |
| `getPackedLightCoords` 是 `public final`、`getOverlayCoords` 是 `public static` | `EntityRenderer` L39 / `LivingEntityRenderer` L154 | 光照与伤害闪白直接复用原版数值，无需自己拼 |

原版矩阵链（`LivingEntityRenderer#render`，逐项）：`scale(entity.getScale())` → `setupRotations`
（`isShaking` 偏航抖动 → `mulPose(Ry(180 - bodyYaw))` → 死亡 `Rz(flip)` / 自旋 / 睡床 / 倒立）
→ `scale(-1,-1,1)` → `scale(entity, …)`（幼体）→ `translate(0, -1.501, 0)` → `model.setupAnim(...)`。
GeckoLib 的同位置：`nativeScale` → `applyRotations`（同样 `Ry(180 - bodyYaw)`，**无** `scale(-1,-1,1)`、
**无** `-1.501`）→ `translate(0, 0.01, 0)`；它的「翻面」全部在烘焙期做了（`origin.x = -(ox+sx)/16`）。

#### 1.2 定案：镜像由构造期声明负责（已实证，不是按文档推的）

本库 `convertToMinecraftSpace` 是纯 `C = diag(1,1,-1)`（Z 镜像），而 `.bbmodel` / `.geo.json` 默认走
`presetBlockbench()`——**它是关着的**。于是两种源文件的输出空间差一次 X 镜像（导出器差异，见
教程 §7.1「坐标惯例」），而 `ObjGeometry` **不携带解析选项**（字段只有 source/vertices/groups/bounds/stats/
embeddedAnimation）——渲染器拿不到「这帧几何来自 geo 还是 bbmodel」。

按矩阵推导（不靠直觉）：以 geo 文件空间顶点 `f` 为基准，GeckoLib 实际画出的是
`Ry(180-y)·M·f`（`M = diag(-1,1,1)` 是它的烘焙期镜像），而本库顶点是 `f/16`，所以本桥要施加
`B = Ry(180-y)·M = Ry(-y)·Z`。**但这个 `M` 只对 geo 通路成立**；同一个矩阵用在 `.bbmodel` 网格上会把
模型转 180°（那才是「与 Blockbench 预览一致」的空间）。

定案采纳「**构造期声明，不猜**」：落地为 `ObjLivingEntityRenderer.ModelSpace` 枚举
（`GEO_EQUIVALENT` 默认 / `BLOCKBENCH_PROJECT`），不引入「按后缀分支」（违反既有 SPI 约定），
也不动 `ObjGeometry` 的数据结构。但「推导出来的 `M` 到底是不是 `diag(-1,1,1)`、叠在骨骼矩阵
之前还是之后」没有采信文档，而是分两步实证：

1. **无头对撞**（`.ref/probe/BoneSpaceProbe.java`，由 `.ref/bonespace.ps1` 驱动，直接挂
   GeckoLib 4.9.3 真实 jar；复跑日志 `.ref/bonespace-verify.log`）：把同一份 geo 分别交给两边烘焙，
   按 UV 对角线配对顶点后，暴力枚举**全部 48 个带符号置换矩阵**求差异矩阵：

   ```
   -x,+y,+z=MX          worst=0.00000
   -z,+y,+x             worst=14.39304
   +y,-x,+z             worst=19.22225        …（其余 47 个全≥ 14.39304）
   -> 1 of 48 mirrors map all 192 baked vertices (105 uv keys)  [UNIQUE]
   ```

   即 `v_gl = MX · v_ours`，`MX = diag(-1,1,1)` 是唯一命中，最差误差 `0.00000`。骨骼链同位对撞：
   `1 of 48 euler conventions admit one global D`，且只有 `zyx` 轴序配 `rotSigns(-1,+1,-1)`
   能把残差压到 `0.000001`（其余五轴序全在 9.8–14.7）；共轭形式
   `C_gl = MX · C_ours · MX` 对 **8 of 8 骨骼链全部成立**。于是
   `C_gl · v_gl = MX · C_ours · v_ours`：**桥只需在调用方 PoseStack 上、骨骼矩阵之前插一个常量
   `MX`**，顶点与骨骼链都不动。顺带纠正了上面推导里的一处含糊——`PoseStack.scale` 是后乘，
   所以「第 0 列取负」与「`MX` 左乘」在 `apply()` 里必须写成 `scale(-1,1,1)` 而不是取负矩阵元素，
   geo 通路的欧拉轴序也按此修正（见 §1.3 的逐相位矩阵）。

2. **游戏内逐相位对撞**：见下节。

#### 1.3 验收记录（`examples/aaa`，`.ref/aaa-ab-run3.log`）

原计划约束是「**不得凭文档定轴向**，未跑成前本节不得标已完成」。已跑成，逐条对应：

| 约束 | 实际做法 | 结果 |
|---|---|---|
| 加一只测试怪 | `AbTestMob`（不可推进、不消失、`clientTrackingRange(64)`），三只同实体类不同渲染器 | ✅ |
| 同一份 `coffin.geo.json` | GL 读 `assets/aaa/geo/entity/`，本桥读 `assets/aaa/models/entity/`（GL 只认 `geo/` 路径），两份一字不差 | 日志坐实：`coffinHash gl=704cbdab3ccb5adb obj=704cbdab3ccb5adb texture=fd918c49b883a5c3` |
| GeckoLib 渲染 vs 本桥渲染（左右对照） | GeckoLib 4.9.3 以 classpath mod 装进 `examples/aaa/libs`，日志 `Mod List` 里确认 `GeckoLib 4 4.9.3 (geckolib)` | ✅ |
| 逐相位定格比对 | 相位机在 `ClientTickEvent.Post`（世界 tick 后、本帧渲染前）逐帧直写 `yBodyRot/yBodyRotO/yHeadRot/deathTime/walkAnimation/setAge`，两边写同一组值 | 10 个相位全过 |
| 可 override 到另一空间 | 第三只怪跑 `anim.bbmodel`，`ModelSpace.BLOCKBENCH_PROJECT` | ✅ |

**主判据不是目测，是矩阵**。两只怪共享同一个相机旋转，而 `lin(M) = C_lin · L` 中的 `L` 对两边相同，
所以**模型矩阵的 3×3 线性部分逐元素相等 ⇔ 本地变换链相等**；平移列含各自世界坐标，不参与判定。
10 个相位均 `linear maxdiff=0.000000`（9 元素全零）：

| 相位 | `glLin` = `objLin`（行优先） |
|---|---|
| `yaw0_south` | `diag(-1, 1, -1)` |
| `yaw180_north` | `identity` |
| `yaw90_west` | `[0,0,-1, 0,1,0, 1,0,0]` |
| `yaw270_east` | `[0,0,1, 0,1,0, -1,0,0]` |
| `walk_interp`（`bodyO=15 body=45`，带插值滞后） | `[-0.736103,0,-0.676869, 0,1,0, 0.676869,0,-0.736103]` |
| `death01` / `death06` / `death12` / `death20` | `Rz` 递增：`[0.916317,0.400454, …]` → `[0.472059,0.881567, …]` → `[0.031732,0.999496, …]` → `[0,1,0, -1,0,0, …]` |
| `baby_scale`（`scale=0.75`） | `diag(0.75, 0.75, 0.75)` |

镜像空间单独判定（不看像素，看矩阵第 0 列是否取负）：

```
[ab] obj_modelspace | space=GEO_EQUIVALENT   expectMirrored=true  mirrorMaxdiff=0.000000 PASS   （逐相位各一次）
[ab] bb_modelspace  | space=BLOCKBENCH_PROJECT expectMirrored=false mirrorMaxdiff=0.000000 PASS
[ab] bb_modelspace  | geoMesh=v504 g8 bones9 bounds(-1.438,0,-0.75)-(1.438,1.312,0.75)
                     bbMesh=v1476 g46 bones11 bounds(0,0,0)-(1,2,1)
```

**同位单飞（消除透视视差的决定性视觉判据）**。左右对照图里两只棺材轮廓看着不同，实测是
**透视视差**而非几何差异：两只相隔 4 格而相机只在 11 格外，观察角差约 19°。为此把 GL 与本桥两只
**轮流传到完全相同的世界坐标**（另一只挪出画面），两张截图取同一区域逐像素比：

```
[ab] solo_gl  | gl{pos=103.5,229.0,139.0} obj{pos=163.5,…} bb{pos=163.5,…}
[ab] solo_obj | gl{pos=163.5,229.0,139.0} obj{pos=103.5,…} bb{pos=163.5,…}
→ 棺材包围盒（92×54）内 diff=0/4968，逐像素完全相同
```

整块裁剪区（190×150）只剩 213 个差异像素（0.747%），全部落在**左侧背景方块轮廓与天空星点**上
（两帧相隔 32 tick，星盘随时间漂移），棺材本体轮廓零红点。做这一步时顺手把两边的
`shadowRadius` 对齐为 `0.9F`，否则脚下阴影会先差一片。

**取证过程撞出的两个坑**（均已写进探针注释，使用方接入自己实体时同样会碰到）：

1. **直改客户端实体会被服务端回正**。原版的 `ServerEntity` 每 400 刻发一次防飘移 teleport 包，
   客户端侧 `setPos` 会被拉回服务端记录的位置——同位对比直接作废（表现为另一只仍在目标格，
   本应消失）。改成 `server.execute` + `ServerLevel#getEntity(UUID)` + `mob.teleportTo(...)`，两边才一致。
2. **隐藏不能挪太远**。要把干扰怪移出画面，距离取 `60`：既出视锥，仍在 `clientTrackingRange(64)`
   内；挪到 260 格会直接被取消跟踪，实体从客户端消失，下一相位取不到引用。

**与 GeckoLib 的一处真实行为差异**（不影响本项验收，但需告知使用方）：同一份
`aaa:animations/chest_entity.animation.json`，GeckoLib 直接拒收整个剪辑
（`Unable to parse animation: animation.chest.opening` → `Invalid keyframe data - multiple starting keyframes`），
本库只对该骨骼打一条 WARN（`同时写了 pre / post 把手，本库只取 post 作为该帧取值`）后继续播放。
即本库对脏动画更宽容，不要把「本库能跑」当作「动画文件合法」的依据。

### 2. 方块声明式通路（`blockstates/*.json`）

- 解析原版 blockstates 的 `variants` / `multipart`，映射到已注册的网格 id，
  让方块接入从「手写一个 BE 渲染器」降到「放一个 json」；
- 仍需 `RenderShape.INVISIBLE` + 库侧统一 BE 渲染，但注册由声明驱动；
- 注意既有坑：方块位置缓存不能只靠事件置 dirty，否则新放方块永不渲染。

### 3. geo 的 UV 保真（`box_uv` / `mirror` / `uv_rotation`）—— 已完成

原标题只写「盒展开 UV」。本轮把**逐面形态**的 `mirror` 与 `uv_rotation` 一并按真实 jar 定案
（两处旧写法被推翻，见下），故改名。

- **`.bbmodel` 侧（本项原来的写法有误）**：`BbModelParser` 那句「`box_uv:true` 暂不支持，会 warn
  并按面铺满整张图」是**过期描述**。Blockbench 保存工程时总会把展开结果写进 `faces[].uv`，
  解析器直接采用即可（已用 `RA3_Soviet_Reactor` 这类 `box_uv:true` 工程逐面核对），实际只记一条
  debug。javadoc 已按实情改写。
- **`geo.json` 侧（ROADMAP 原先漏记、影响面更大）**：Bedrock 导出件**不写**逐面矩形，`uv` 退化成
  一个偏移数组 `[u,v]`，六面矩形要由消费方自己展开。此前 `GeoJsonParser` 只认对象形态，数组形态
  一律按整张图铺 —— BR_RP 的 6440 个 cube 里 **3655 个（57%）** 走的是这条被忽略的路径。

实现口径（双向取证，不靠文档推断）：

| 证据 | 取到的事实 |
|---|---|
| Blockbench 核心 `Cube.updateUV`（`app.asar` → `bundle.js.map → sourcesContent`） | face_list 六面矩形与 `mirror_uv` 的两步处理（先逐面翻 U 端点，再整体交换 east/west）；`texture==null` 的面跳过 |
| Blockbench `Cube.size(axis, true)` + bedrock `Format.box_uv_float_size` 未开 | 展开尺寸一律 `Math.floor(size + 1e-7)` |
| GeckoLib 4.9.3 `BakedModelFactory.Builtin`（本机 jar 经 Vineflower 反编译） | 六面矩形与 BB 一致；`inflate = cube ?? bone`、`VertexSet` 三轴同值外扩；缺 mirror 时换 U 方向 |
| GeckoLib 4.9.3 **真实 jar 无头对撞**（`.ref/probe/GlPairProbe.java`，入口 `KeyFramesAdapter.GEO_GSON → GeometryTree.fromModel → BakedModelFactory.DEFAULT_FACTORY`） | 把「读反编译源码」升级成「跟 jar 跑出来的数比」，见下「jar 实测口径」 |

**jar 实测口径（推翻两处旧写法）**：

- `constructCube` 只在开头读一次 `boolean mirror = cube.mirror() == Boolean.TRUE`，`buildQuad` 里那
  两处 `mirror || cube.mirror() == TRUE` 是冗余 —— **骨骼级 mirror 从不参与烘焙**，坐实了下条「遗留
  分歧」。
- `VertexSet#verticesForQuad(dir, boxUv, mirror)`：`WEST→mirror?east:west`、`EAST→mirror?west:east`，
  而 `UP/DOWN` 的互换条件写的是 **`mirror && !boxUv`**。所以旧文档那句「逐面形态里 Blockbench 早已
  把翻面烘进 `uv`，多余的 `mirror` 记 debug 并忽略」**是错的**：逐面形态的 mirror 不但生效，还会互换
  up/down 的 ring，而盒展开形态不换帽面——这是两形态唯一真正分歧处，库侧已按
  `planeOfRing(slot, mirror, boxUv)` 实现。
- 盒展开分支硬写 `FaceUV.Rotation.NONE`，即 **`uv_rotation` 只在逐面形态生效**（本库此前完全没读
  该字段，属新增支持）；`GeoQuad.build` 的 `!mirror → swap(u, uWidth)` 对应库侧 `ringUv`。
- `FaceUV.Rotation.fromValue(v)` = `values()[v % 360 / 90]`，越界则记 error 后按
  `Mth.floor(|v| / 90F) * 90` 重算：`-90 → CW90`、`-400 / 400 → NONE`。库侧 `uvRotation` 逐条对齐，
  fallback 也用 `(float)` / `90.0F` 以免 double 除法在边界上翻档。
- box_uv 尺寸是**无条件 `Math.floor`、不带 BB 那个 `+1e-7`**。本库保留容差；实测 BR_RP 全部 19344 个
  size 数值无一落进这个窗口（`epsilon-fires=0`），故对撞零差异。
- `UVUnion`：数组形态原样收下（长度为 4 时只用 `uv[0]/uv[1]`，与库侧 `floatsOf(el, 2)` 同语义）；
  cube 完全没有 `uv` 时 **GeckoLib 自己 NPE 拒收**，本库退化为整张图（容错超集）。

要点：`inflate` **只动几何不动 UV**（展开按未 inflate 的 `size`）；缺 `pivot` 的逐 cube 旋转取
**未 inflate 的盒中心**，免得锚点随 inflate 漂移；展开后面积为 0 的面（薄板侧面）直接不发——
GeckoLib 会发一个四角重合的零面积环，两边都采不到像素。

**验收（三条独立通路，全部无头）**：

| 探针 | 覆盖 | 结果 |
|---|---|---|
| `GlPairProbe`（真实 jar 对撞，合成件） | boxUv 的 plain / mirror / boneMirror / inflate / boneInflate / nonUniform / nonUniformMirror / fractional / thinPlate + perFace 的 plain / negative / rot `0·90·180·270·360·-90·400` / mirror / mirrorCaps | **20 checks, 0 failed** |
| 同上 `-corpus E:\BR_RP`（真实语料） | 451 件里 375 件可比（其余归属见下） | `rings=14168 cornerBad=0 missing=0` |
| `GeoProbe`（自洽 + BB 侧口径） | 48 条数值断言 | **48 checks, 0 failed** |

两条方法论坑（都修在探针侧，不是库侧）：

- 立方体角点被 3 个面共用，**不能按单点配对**；要按整面 4 角点的集合配，且配对必须**消费式**——
  零厚度轴会让 north/south 落在同一物理平面，早先 `boxUv/thinPlate` 把 GL 的 south 配到了我们的
  north，报的是假差异。
- corpus 规模下 GL 的 baked 顶点是**骨骼局部**（层级矩阵在渲染期才施加），而本库把整条链烘进了
  顶点；所以只有「自身与全部祖先旋转均为 0、且 cube 自身 rotation 为 0」的立方体可按位置配对
  （`collectClean` 的 `ancestorsStraight`）。首版漏了祖先旋转，报出 `missing=856 cornerBad=24`；
  修正后归零，那 24 个属配对伪影而非库缺陷。

`corpus` 里其余 76 件的归属：`geckolibRefused=1`（`custom_skeleton_horse.geo.json`，见「开放问题」）、
`noUnrotatedCube=75`（整件都在旋转，无法按位置比对，属探针限制）。已量化的**无害分歧**：GL 发零面积
几何环 736 个（`collapsed`，本库不发）、几何有效但 UV 矩形退化的 23 个（`uvCollapsed`）。

**遗留分歧（已按 GeckoLib 口径实现并写进类 javadoc 与教程 §7.1）**：`GeoBone.getMirror()` 在 GeckoLib 全库
**无任何调用** —— 它只认 cube 级 `mirror`；而 Blockbench 重导入时会继承 bone 级。两者仅在
「bone `mirror:true` 且该 cube 未写 `mirror`」时分歧。本项目视觉基准是 GeckoLib 渲染，故不继承。

### 4. 从 1.3.0 顺延的项

| 项 | 现状 | 要做的 |
|---|---|---|
| geo 成品的逐像素抽查 | 坐标惯例已由成对导出件实证，UV 落面已由真实 jar 对撞定案（见上项），库侧无需再改 | **已游戏内抽查结案**：实体桥验收的同位单飞试验里，同一份 geo 在 GL 与本桥下渲染，棺材包围盒内 `diff=0/4968` 逐像素相同（见 §1.3）——贴图落面与 GL 完全一致 |
| cube `inflate` / `mirror` / `uv_rotation` | **已完成**（含 bone 级 `inflate` 回退、box_uv 数组形态展开、逐面形态 mirror 的帽面互换与 `uv_rotation` 容错） | 无；批扫见下 |
| 1.3.0 任务 7（多层叠加）/ 8（播完回调） | ✅ 已完成（见文末「完成记录」） | 无；`AnimationPlayer.playOverlay` / `stopOverlay`，默认覆盖层，`setOverlayAdditive(true)` 为增量叠加；`onFinished(CompletionListener)`，base / overlay 分层触发 |
| 原版 `.json` 的动画 | ✅ 已完成（见文末「完成记录」） | 无；语义已定案：每个 `elements[]` 为合成骨骼，模型 JSON 内嵌 `objmeshlib:animation` / `objmeshlib_animation` |

#### 本轮批扫结果（`.ref/geoprobe.ps1 -batch <root>`）

| 语料 | 文件 | cube | 形态分布 | 结果 |
|---|---|---|---|---|
| `examples/` | 4 | 56 | boxUv 50 / perFace 6 / mirror 8 / inflate 2 | 0 异常 |
| `E:\BR_RP` | 451 | 6440 | boxUv 3655 / perFace 2785 / mirror 571 / inflate 1129 | 450 解析成功、0 崩溃、0 NaN |

`verticesOutsideSheet=280` 已逐档定性，**全部是作者数据，不是展开算错**：纯逐面形态 230（14 件，
本次未触碰的既有行为）+ 混合文件 32（把数组 `uv` 剔掉重算，`fromBoxUv=0`）+ 纯 box_uv 18（3 件，
手算逐件吻合：`steel_sword` 的 `[1,7,2] @ uv[0,30]` → `30+2+7=39`、`wooden_wand` 的
`[2,24,2] @ uv[21,9]` → `9+2+24=35`、`small_plane` 的 `[16,16,0] @ uv[0,0]` → 薄板 south 面右缘
`2sz+2sx=32` 而图集只声明 16px；GeckoLib 同布局同结果）。

#### 开放问题

| 问题 | 证据现状 | 下一步 |
|---|---|---|
| ~~文件面名 → 平面的归属（east/west 落在哪个轴）~~ **已结案** | 不再靠 BB `compileCube` 的源码推断——用真实 jar 跑出来（`glpair.ps1 -rects`，geo 文件空间）：无 mirror 时 `west→x+`、`east→x-`、`north→z-`、`south→z+`、`up→y+`、`down→y-`；`mirror` 时 box_uv 只换 west/east，逐面形态还换 up/down。根因：GL 烘焙时先把整盒沿 X 镜像（`origin.x = -(ox+sx)/16`），而本库顶点取原值，所以该表与 BB 的面名约定不必一致 | 已写进 `planeOfRing` 与教程 §7.1 的表；只剩上表的游戏内抽查 |
| 旧版 geo 顶层布局 | `geometry.<name>` + 顶层 `texturewidth/textureheight`（无 `minecraft:geometry` 数组） | **1.5.x 已支持**：`GeoJsonParser` 归一成带 `description` 的现代形态再走原通路；GeckoLib 仍拒收 |

### 5. 离线校核台接入 MCP —— 已完成

**目标**：让外部 AI 不用开游戏、不用读日志文本，就能直接调这套无头判据做模型/动画校核取证。
工具本体（`tools/`）在此之前已经存在，本轮加的是**门面层**，细节见 `tools/README.md`。

四项决策，都按「代码级现状」而不是按想象定：

| 决策 | 理由 |
|---|---|
| 手搭 stdio JSON-RPC 2.0，不引官方 MCP SDK | 这层的价值就是零新依赖 + 离线可构建 + 复用库的**真实解析链**；引 SDK 会把 reactor/jackson 一类拖进一个只做取证的工具里。JSON 侧只用手边已有的 gson 2.10.1 |
| MCP 只做门面，**一条判据都不重写** | `McpTools` 只把 `Inspector`/`Pair`/`Audit`/`AnimSampler`/`Report` 的既有结论搬成 JSON。判据分叉（日志说 3 个错、JSON 说 2 个错）比少几个工具严重得多 |
| 不做离线渲染截图 | 无头、不建 GL 上下文是既有约束；像素级结论仍走游戏内 A/B（§1.3）。这里只出**可复算的数** |
| 启动器 = `mcp-server.cmd` 两步走 | 协议口是进程 stdout，不能让 PowerShell 站在客户端与 JVM 之间当文本渲染器；而 classpath 约 14 KB 超过 `cmd.exe` 8191 字符上限，只能走 `java @argfile` |

两处实现约束值得单独记，它们是这类门面最容易破的地方：

- **抢 stdout 必须早于任何 MC 类初始化**。log4j 的 console appender 绑定的是它创建那一刻的
  `System.out`，晚一步 `[main/WARN]` 就混进报文，客户端解析直接崩。所以 `System.setOut(System.err)`
  放在 `ToolsMain.dispatch` 判定 `mcp` 的分支里，而不是在服务内部。
- **失败分两层**：报文坏 / 方法不存在走 JSON-RPC `error`（-32700/-32600/-32601/-32602/-32603）；
  工具跑通但资源有问题（哪怕抛异常）回 `isError: true` 的普通结果——「这个模型有 3 个错」正是
  调用方要的结论，不是通信故障。

**顺带挖出的工具级 bug（比 MCP 本身更有价值）**：`Pair` 早先把 joml `Matrix4f` 的平移读在
`m03/m13/m23`，而该库的平移在 **`m30/m31/m32`**（`get(3,0..2)`；仿射矩阵的第四列恒为 0,0,0,1）。
后果是校验台报的 `mat_trans` **恒为 0** —— 也就是「动画到底有没有作用到顶点」这一步
在加了 MCP 之前一直是盲的。修复后同一份夹具给出 `mat_trans=3.3809,2.7495,0.0000`，
并顺带让 `AnimSampler` 在真实数据上触发 `loop_open`（`loop_gap lid=3.9960/49.9500度`）。
该断言已回写进 `SelfTest.pairModelTranslation`（第 25 条），如果哪天又读错列，
`selftest` 会直接红，而不是只靠冒烟脚本拦截。

**接上真实客户端与真实语料后抓出的三件事**（都是冒烟脚本和夹具测不到的）：

| 发现 | 证据 | 处置 |
|---|---|---|
| 旧版 geo 顶层布局 | 曾拒收；现已归一支持（见上表） | 已完成 |
| 一个非法文件名能把整批校核带崩 | 批扫 `E:\BR_RP` 在 `steel_pickaxe,animation.json` 上抛 `ResourceLocationException`（逗号不在 `[a-z0-9/._-]`），整轮退出、零结论 | `HeadlessEnv.locate` 改抛可捕获的 `Unaddressable`，`Inspector` 回 `path_not_addressable` 跳过该件，`Audit` 循环再加一层兜底；`SelfTest` 补第 26 条钉住 |
| `no_textured_material` 对 geo 是 100% 命中的格式必然结果 | 批扫 451 件 geo 会得 451 条同样的告警 | geo 路由降级成 `mtl_note` 原始行；降级后同一批只命中 21 件真信号（见 `tools/README.md` 基线） |

**验收（两条独立通路，全程无头）**：

| 探针 | 覆盖 | 结果 |
|---|---|---|
| `tools/objtools.ps1 selftest` | 夹具生成 → 解析 → 采样 → 断言 | **67 passed, 0 failed** |
| `tools/mcp-smoke.ps1` | 真实 stdio 会话：协议纯净度、8 工具应答、逐帧数值非零、规则透传、`-32601`/`-32700`/`bad_request` 分档 | **22 passed, 0 failed** |

两次运行的原始报文与诊断都落盘（`tools/out/smoke-run*.log`、`tools/out/mcp-session.log`），
符合「结论必须能落盘复查」。注册写在用户级 `~/.qoder/mcp.json`，指向 `E:\objdev\tools\mcp-server.cmd`
——用 ASCII 联接而不是仓库真路径，因为 `javac` 读 `@argfile` 用平台字符集，详见 `tools/README.md`
的「前置条件」。

### 6. `/objpreview`、O 键操控界面与本机网页控制面板 —— 已完成

- **定位**：可视化自查工具，不属于对外 API；不注册方块 / 物品、不接管原版渲染、
  不提供玩法 GUI 编辑器。聊天命令仅开发期，O 键游戏内操控界面与网页面板随发布 jar 一并给玩家使用。
  用法与命令清单写进 `docs/接入教程.md` §13.2 / §13.2.1 / §13.2.2。
- **注册条件**：`ClientBootstrap.registerPreview()` 在 dev / 生产包均挂
  `ModelPreview.INSTANCE::onRenderLevel`、`PreviewScreenBinding::onTick`（`O` 键打开 Screen，
  按键由模组总线 `RegisterKeyMappingsEvent` 登记）与 `PreviewWebServer.INSTANCE::onTick`
  （首次 tick 起本机回环 HTTP 服务）；只有 `!FMLEnvironment.production` 才经
  `RegisterCommandsEvent` 注册 `/objpreview` 聊天命令，生产包与专用服不挂该命令。
  实现在 `internal/client/preview`（`@ApiStatus.Internal`）。
- **游戏内 O 键操控界面**：`PreviewScreen` 是不暂停游戏的左侧半透明窄栏（保留世界视野），
  三页签 `模型` / `动画` / `校准` 覆盖目录扫描与候选表、显示/隐藏/重载/截帧、动画剪辑与定格/扫帧、
  八项解析与诊断开关、数值变换与对齐，底部命令框回车执行任意白名单命令并回显；
  状态读 `ModelPreview.stateJson()`、命令走 `PreviewCommands.executeForWeb`，与网页和聊天命令同源，
  且完全在主线程运行、不发网络包。
- **能力**（38 个子命令）：目录候选表与显示（`list` / `queue` / `next` / `prev` / `show` / `mesh` /
  `hide` / `on` / `reload`）、锚点与变换（`here` / `pos` / `dist` / `follow` / `scale` / `rot` / `yaw` /
  `off` / `reset` / `spin` / `align` / `box`）、解析校准（`ps` / `flipz` / `flipv` / `ds` / `gpu` /
  `info`）、内嵌动画定格与扫帧（`anim` / `clips` / `clip` / `aspeed` / `atime` / `asweep`）、
  4×2 诊断网格（`probe`）和按帧截屏（`snap` / `snapauto` / `snapdelay`）。状态写
  `config/objmeshlib_preview.json`，截图落 `screenshots/objpreview-NNN.png`（取不到游戏目录时退回 `runs/`）。
- **协议约束（刻意规避的坑）**：命令树要经 `ClientboundCommandsPacket` 同步给客户端，自定义
  `ArgumentType` 若未在 `ArgumentTypeInfos` 登记，会在 `placePlayer` 阶段抛
  `Unrecognized argument type` 把玩家踢出世界。故全树只用原版已登记的 `brigadier:string`
  （`greedyString`），拿到整段剩余后自行分词，顺带兼容 Windows 反斜杠、中文与含空格路径。
- **本机网页控制面板（dev / 生产包均可用）**：`PreviewWebServer` 用 JDK 自带 `jdk.httpserver` 只绑
  `127.0.0.1`、系统分配空闲端口，启动时生成 128 bit 随机令牌，带令牌的完整地址写进
  `config/objmeshlib_preview_web.json` 并打日志（配置里写 `"enabled": false` 可关闭），进程退出自动关服，
  零新第三方依赖。面板是 `src/main/resources/net/objmeshlib/internal/client/preview/panel.html`
  单文件离线页（三栏：候选表 / 变换与锚点 / 动画校准与截图，外加命令回显）；
  `GET /api/state` 读 `ModelPreview.stateJson()`、`POST /api/cmd` 走
  `PreviewCommands.executeForWeb`（与命令树同源白名单），所有请求排进 `ClientTickEvent.Post`
  主线程队列执行，不并发碰 GL；只接受本机 Host 与本机 Origin，所有请求必须带随机令牌
  （Cookie / `X-ObjPreview-Token` 头 / `?t=`，常量时间比较），截图静态路由只放行
  `objpreview-<数字>.png`，请求体限 64 KB，页面附 CSP 与 `nosniff` 头。
- **验收口径**：本机网页控制面板已于 12/26 在真实客户端内完成游戏内取证（27/27：令牌鉴权、中文路径目录扫描、
  `arm.bbmodel` 装载 420 三角面、变换与校准、`extend` 剪辑定格 0.5s、4×2 诊断网格、854×480 截帧且
  `renderFailures=0`；证据在 `_agent_out/launch/functional-test/result.json` 与 `ingame-preview.png`，
  客户端日志 `_agent_out/launch/logs/client-run.log`）。
- **12/29 客户端复验**　用 Gradle 产出的 1.4.0 测试包在单人存档副本中完成 18 项检查，渲染异常数为 0。
  覆盖 O 键映射、首项与第二项选模、命令框回车、滚动、复位、Esc、中文路径、OBJ 与 BBModel 独立缩放、
  MTL 贴图、同路径 PNG 热重载、资源包目录、动画定格及开发聊天命令。另通过网页接口检查选模、变换和截帧。
  攻击连招和四类事件验证到客户端回调，实际效果由调用方处理。验证记录存于本地 `build/preview-check/verified/game/checks.txt`。
- **12/29 发布验证**　补齐本地 Maven 镜像和依赖后，Gradle 9.7.1 离线构建通过，完整执行 `createMinecraftArtifacts`。
  在独立的 Minecraft 1.21.1、NeoForge 21.1.265 正式客户端中使用单人存档副本和测试辅助模组完成 19 项检查。
  确认生产模式生效、开发预览命令未注册、O 键和本机网页可用，渲染异常数为 0。测试辅助模组不随发布件分发。

---

## 版本 1.5.0 —— 性能与蒙皮（可长期滚动）

| 项 | 状态 | 说明 |
|---|---|---|
| 实例化批渲染 | ✅ | `renderBatch` 变换批处理；共享 VBO、按实例提交（非硬件 instancing） |
| 平滑蒙皮权重 | ✅ | 权重文件 + CPU 线性混合；默认仍单骨刚性 |
| 材质 / UV 动画 | ✅ | `ObjRenderOptions.uvScroll` |
| 纹理 mipmap / 各向异性开关 | ✅ | `ObjTextureFilter`（默认关；内嵌贴图 + 显式 apply） |

---

## 发布工程（每个版本穿插执行）

- 每版：annotated tag `v<ver>` 指向该版**源码提交**（文档类后续提交不移动 tag）；
  Release 三件资产 `jar` / `-sources.jar` / `.zip`（含 README、接入教程、INSTALL.txt）。
- 1.3.0 起补 **javadoc jar**：公开库的开发者体验，且能暴露悬空 `{@link}`（既有规范要求引用只指向真实存在的符号）。
- `README.md` 能力表与 `docs/接入教程.md` 随版本同步；新格式接入必须配一节教程 + 一条 FAQ。
- 版本号即承诺：`net.objmeshlib.api` 是稳定契约，破坏性变更只能出现在主版本。

---

## 明确不做

| 不做 | 原因 |
|---|---|
| 依赖 Geckolib 或任何第三方动画库 | 前置库定位，架构约束明确禁止 |
| 游戏内 GUI 编辑器 | 已因此删过一整包代码；库只暴露接口，不做玩法界面。`/objpreview`、O 键操控界面与本机网页面板只是预览与诊断工具（§1.6），不是可视化编辑器；网页随生产包提供但仅限本机浏览器 + 令牌，不提供远程访问 |
| 库内探测/改写 GPU 选卡、改用户系统设置 | 黑屏属环境问题，既定处置是文档化（FAQ Q11）而非自愈 |
| 扫描命名空间猜资源、隐式拼接 id | 「零隐式」是既有契约，id 就是真实文件路径 |


### 完成记录（本轮）

| 项 | 状态 | 说明 |
|---|---|---|
| 1.3.0 任务 7 多层叠加 | ✅ | `AnimationPlayer.playOverlay` / `stopOverlay`；默认覆盖层，`setOverlayAdditive(true)` 为增量叠加 |
| 1.3.0 任务 8 播完回调 | ✅ | `onFinished(CompletionListener)`；base / overlay 分层触发 |
| 方块声明式通路 | ✅ | `assets/<ns>/objmeshlib/blockstates/*.json` + `ObjBlockMeshes.bind` + `ObjBlockEntityRenderer`；缓存按首次渲染创建 |
| 原版 `.json` 动画 | ✅ | 语义见下；`objmeshlib:animation` 内嵌剪辑；elements → 合成骨骼 |
| 工具内嵌贴图误报 | ✅ | `Inspector` 认 `BbTextureStore` 内嵌字节，不再对合成 id 报 `texture_missing` |
| dev-only `/objpreview` 聊天命令 | ✅（代码 + 教程落地；单人测试存档已验证命令执行） | `internal/client/preview` 38 个子命令，只在 `!FMLEnvironment.production` 经 `RegisterCommandsEvent` 注册；见 §1.6、教程 §13.2 |
| O 键游戏内操控界面（dev + 生产包） | ✅（已游戏内取证，见 §1.6） | `PreviewScreen` + `PreviewScreenBinding`，不暂停游戏的左侧窄栏，与网页同源分派；窗口截图确认渲染/状态/开关，命令框输入与回车已验证；见 §1.6、教程 §13.2.1 |
| 本机网页控制面板（dev + 生产包） | ✅（已游戏内取证 27/27） | `PreviewWebServer` + 单文件 `panel.html`，仅 `127.0.0.1`、128 bit 随机令牌鉴权、主线程队列执行，可配置关闭；见 §1.6、教程 §13.2.2 |

#### 原版 `.json` 动画语义（已定案）

原版模型无骨骼。本库把每个 `elements[]` 条目视为一根合成骨骼：有 `name` 用该名，否则 `element_<index>`；一律挂到合成 `root`，pivot 取 from/to 中心。动画入口：模型 JSON 内嵌 `objmeshlib:animation`（或 `objmeshlib_animation`），格式同自家 `format_version: 1` 剪辑，骨骼名对齐元素名。不扫描、不猜扩展名拼接。也可另用 `ObjMeshLib.register` 配对独立动画资源，只要骨骼名一致。

#### 1.5.0 本轮范围（加法 API，默认行为不变）

| 项 | 本轮 | 落地形态 |
|---|---|---|
| 实例化批渲染 | ✅ | `ObjMeshRenderer.renderBatch(... Matrix4f[] instanceTransforms)`：共享常驻 VBO，按实例换模型矩阵分别 `glDraw`；**不是**硬件 `glDrawElementsInstanced`（那要改 shader/顶点格式，属破坏性契约） |
| 平滑蒙皮权重 | ✅ | `SkinWeights` + `SkinWeightLoader`（权重文件）；`ObjGeometry.withSkinWeights`；CPU 路径逐顶点线性混合最多 4 骨；有权重时自动禁用 VBO（装箱布局仍为单骨刚性，不破上传契约） |
| 材质 / UV 动画 | ✅ | `ObjRenderOptions.uvScroll(u,v)` / `hasUvScroll()`；CPU 提交时加到 UV；非零时禁用 VBO |
| 纹理 mipmap / 各向异性 | ✅ | `ObjTextureFilter.setGenerateMipmaps` / `setMaxAnisotropy`（默认关）；作用于内嵌 bbmodel 贴图与 `apply(AbstractTexture)`；**不改**原版图集 |

方块声明 `when`：补齐原版 `OR` / `AND` 嵌套，以及 JSON 数组形态的属性值（旧实现 `getAsString()` 遇数组会抛）。



## 附加完成记录 —— 攻击方式 / 特效组件 / 特殊动作接入（additive，未改默认播放）

> 库侧能力，**不做**伤害、命中判定或实体战斗逻辑。旧动画文件无这些通道时行为与此前完全一致。

| 能力 | 公开 API | 说明 |
|------|----------|------|
| 攻击方式 | `AttackActions` / `AnimationPlayer.attacks()` / `ObjInstance.playAttack` | 样式→剪辑映射；默认 overlay 播放；`chain` 在 overlay 完成后接招；复用 `playOverlay` + `addCompletionListener` |
| 特效组件 | `AnimationEvent`（EFFECT/PARTICLE/SOUND）+ `onEvent` / `onAnimationEvent` | 解析 bbmodel effects animator、geo `particle_effects`/`sound_effects`/`effects`、自定义 JSON `events`；播放越过关键帧时各触发一次 |
| 特殊动作接入 | `AnimationEvent.Kind.INSTRUCTION` + `AnimationBuilder.instruction` / Bedrock `timeline` / BB timeline 通道 | 代码与文件时间轴指令；循环按周期重复；`setTime` 寻时不回放旧事件 |

寻时语义：`AnimationPlayer.setTime` 只重定位事件游标，不回放已经越过的事件。

## 附加完成记录 —— 预览副本持久化（`/objpreview place`）

> 只动 `internal/client/preview`，不碰 `net.objmeshlib.api` 契约，也不是玩法层的方块实体系统：
> 副本是**渲染期的世界装饰**，没有碰撞、没有 Loot、不参与红石。

| 能力 | 落地形态 | 说明 |
|------|----------|------|
| 副本落盘 | `PlacementStore` | `<存档>/data/objmeshlib/<维度名哈希>/<12 位十六进制 id>/placement.json` + `assets/placed/…`；多人走 `config/objmeshlib/servers/<服务器 ip 哈希>/`；`unplace` 改名成 `.removed-<id>` 保留，不递归删存档目录 |
| 双放置模式 | `place [free\|block]` | 模式随每条副本落盘。`free` = 原样世界坐标；`block` = `snap(x,y,z) = (floor(x)+0.5, floor(y), floor(z)+0.5)`，幂等且负坐标正确，重启后仍贴方块网格 |
| 结构组 | `group` / `groups` / `movegroup` / `removegroup` / `retag` | 多方块结构一批件当一个东西摆。**组只是 settings 里的标签**（不进目录名、不参与路径），限长 48、去控制字符、比较不分大小写；`block` 副本整组平移后重新贴格心 |
| 角色模型 | 随 `settings()` 快照持久 | `animate` / `animSpeed` / `animTime` / `clipName` 一起进记录，副本重进世界后继续播内嵌动画或定格到指定帧；**不做**绑定实体跟随、不做多剪辑状态机（定案为静态摆在场景里） |
| 渲染接线 | `RenderLevelStageEvent.Stage.AFTER_PARTICLES` | `WorldPlacements` 按维度持有实例，每帧 `drawPlacement` → `updateAnimation`；副本强制 CPU 提交（`gpuBuffers(false)`），几何 id 带 `placed/<副本号>/` 故同文件多副本各自解析 |
| 旧记录兼容 | `modeOf` / `groupOf` | 缺 `placeMode` 读成 `free`、缺 `group` 读成散件；标量按字符串收下，对象/数组这类读不出的形状丢弃而不抛，不让一条坏记录带崩整份存档 |

### 验证

**离线**：`tools\place-check.ps1` 跑 59 条断言（吸附、模式、归组、平移、依赖随件、逃逸路径与越界拒绝、`staging` 失败清理），尾行 `[place] failed=0 result=ok`；
`tools\objtools.ps1 selftest` 并到 126 条（126 passed / 0 failed）；`.ref\dev.ps1 jar` 与 `assemble` 通过。

**真机两个独立会话**（12/29，`runs/saves/preview`，NeoForge 21.1.265 + ObjMeshLib 1.4.1，驱动脚本 `.ref\placedrv.ps1`）。
取证走库自带 dev 客户端的本机网页面板入口 `POST /api/cmd` —— 它与 O 键界面、聊天命令共用同一份
`PreviewCommands` 白名单分派，所以是同一套代码路径；两轮之间靠关闭客户端窗口触发原版「Saving worlds」
收尾（比断线重连更强：进程真的换了一个）。逐条结果落在 `.ref\tmp\place-evidence\evidence-{record,verify}.json`。

| 会话 | 断言 | 事实 |
|------|------|------|
| record | 14 PASS / 0 FAIL | `group kit_gate` 后放三件：两件 `place block`、一件 `place free`（`bench.bbmodel` 定格 `prep @0.5s`）；`movegroup 3 0 2` 后三件各自精确位移 (3,0,2)，`block` 两件仍落格心（`x%1=0.5 y%1=0 z%1=-0.5`，负 z 正确） |
| verify | 38 PASS / 0 FAIL | 重进同一存档列出**同样三个编号**，坐标＝上次平移后的值，`loaded=true / failed=0`；`retag <编号> kit_gate2` 后 `groups kit_gate2` 只含 1 件，`movegroup -3 0 -2 kit_gate2` 把它精确搬回而另两件一动没动；`unplace` 后清单剩 2 件、目录改名 `.removed-<编号>` 保留 |

同一轮还把存档目录树直接扫了一遍：`assets/placed/models/block/foo.obj`（764B，两件副本哈希相同
`5B8E3C70…`）连 `foo.mtl`（43B）和 `assets/placed/textures/block/foo_tex.png`（225B）一起随件——
`mtllib` / `map_Kd` 依赖是真拷进存档，不是回头引用原始路径；`bench.bbmodel` 那份 `placement.json` 里
`animate=true / animTime=0.5 / clipName=prep / placeMode=free / group=kit_gate` 全部还原，而更早放的两件
`block` 副本因为当时还没 `clip` / `atime` 过，记录里根本没有 `clipName` / `animTime` 键——旧形状照读不误；
`.placing-*` 遗留 0 个。
