# ObjMeshLib 路线图

> 定位：**公开前置库**（CurseForge / Modrinth 分发，被其他模组 `required` 依赖）。
> 因此判断功能优先级的标准是「**能否降低使用方接入成本 / 扩大可覆盖的模型来源**」，
> 而不是功能数量。库的既有边界不变：只被依赖、不主动注册内容、不做 GUI、不依赖 Geckolib。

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
| 原版 `.json` 的**动画** | ❌ | `JavaModelParser` 只出几何；原版 `.json` 无骨骼概念，需先定语义 |
| 实体 / 护甲渲染桥 | ❌ 1.2.0 已整包删除 | `api/attach`、`internal/client/attach` 不存在 |
| 方块声明式通路（`blockstates/*.json`） | ❌ | 现需使用方手写 BE 渲染器 |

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

任务 1–6 已完成并在 dev 客户端取证；任务 7（多层叠加）、8（播完回调）未动。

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

### 1. 实体渲染桥 `ObjLivingEntityRenderer`

- 提供 LivingEntity 渲染基类，接管模型矩阵与提交，跟随原版旋转/蹲伏等由钩子可选覆写；
- 硬约束（已核实，勿凭经验猜）：
  - 21.1.265 **不存在** 21.2+ 的 `RenderPipeline` / `RenderTypeProvider`；
    只能复用原版实体着色器与 `RenderType`，自定义图层走 `RegisterNamedRenderTypesEvent`；
  - 实体系 `RenderType` 一律绑 `DefaultVertexFormat.NEW_ENTITY` 且 mode 为 `QUADS`，
    写三角形必须补退化第四顶点；
  - `BakedModel.applyTransform` 属 21.2+，本版本取变换只能用已 deprecated 的 `getTransforms()`。
- **护甲作为实体桥的特例**复用同一基类，**不恢复** 1.2.0 删掉的 `objmeshlib_attachments.json`
  配置驱动与编辑器 GUI 那条老路（维护成本已被实际删除证明）。

### 2. 方块声明式通路（`blockstates/*.json`）

- 解析原版 blockstates 的 `variants` / `multipart`，映射到已注册的网格 id，
  让方块接入从「手写一个 BE 渲染器」降到「放一个 json」；
- 仍需 `RenderShape.INVISIBLE` + 库侧统一 BE 渲染，但注册由声明驱动；
- 注意既有坑：方块位置缓存不能只靠事件置 dirty，否则新放方块永不渲染。

### 3. `.bbmodel` 的 `box_uv: true`（盒展开 UV）

`BbModelParser:55` 的已知 TODO；影响部分 Blockbench 件的贴图正确性。

### 4. 从 1.3.0 顺延的项

| 项 | 现状 | 要做的 |
|---|---|---|
| geo 成品的逐像素抽查 | 坐标惯例已由成对导出件实证（见上文定案），库侧无需改动 | 修好 Blockbench MCP 加载壳后顺手抽查一次即可；真正的功能项是下面的 `inflate`/`mirror` |
| cube `inflate` / `mirror` | `GeoJsonParser.readCube` 不读这两个字段 | 按 Bedrock 语义补 `inflate`（沿法线外扩）与 `mirror` 镜像 UV；不影响已有件 |
| 1.3.0 任务 7（多层叠加）/ 8（播完回调） | 未动 | 与实体桥一起排，避免 API 定型两次 |
| 原版 `.json` 的动画 | 未动 | 先定语义（原版无骨骼，只能做 element 级 `rotation`/`translation` 关键帧），再定入口 |

---

## 版本 1.5.0 —— 性能与蒙皮（可长期滚动）

| 项 | 说明 |
|---|---|
| 实例化批渲染 | 同模型多实体/多方块一次提交；常驻 VBO 已有，缺的是变换批处理 |
| 平滑蒙皮权重 | 一期决策已预留「API 一次定型不做破坏性变更」，此处按权重文件接入 |
| 材质 / UV 动画 | 流体、能量、粒子类方块的贴图滚动 |
| 纹理 mipmap / 各向异性开关 | 远处模型闪烁问题 |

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
| 游戏内 GUI 编辑器 | 已因此删过一整包代码；库只暴露接口，不做界面 |
| 库内探测/改写 GPU 选卡、改用户系统设置 | 黑屏属环境问题，既定处置是文档化（FAQ Q11）而非自愈 |
| 扫描命名空间猜资源、隐式拼接 id | 「零隐式」是既有契约，id 就是真实文件路径 |
