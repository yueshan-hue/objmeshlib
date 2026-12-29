# tools/ —— 离线校核台与 MCP 门面

这一层**不在发布产物里**，也不参与 `build.gradle` 的 sourceSet。它是给人和给外部 AI 用的
取证工具：不启动游戏、不开 GL，直接用仓库里编译出来的 `net.objmeshlib` 类去解析真实的
`.geo.json` / `.animation.json` / `.bbmodel` / `.obj`，把「游戏里会怎么表现」提前算出来。

```
tools/
├── objtools.ps1        人类入口：parse / audit / pair / selftest / mcp / prepare
├── place-check.ps1     放置落盘探针（复用 prepare 的 classpath，只换主类）
├── mcp-server.cmd      MCP 客户端真正要指的那个启动器
├── mcp-smoke.ps1       端到端冒烟（22 条断言），改工具后先跑它
├── src/net/objmeshlib/tools/
│   ├── ToolsMain.java      命令分派、classpath 体检、参数口径
│   ├── HeadlessEnv.java    无头 ResourceManager（把散装文件镜像进暂存 pack）
│   ├── Inspector.java      单文件判据（几何 / 动画）
│   ├── Pair.java           模型+动画配对采样（逐时刻定格）
│   ├── AnimSampler.java    采样之上的规则（跳变 / 循环缝 / NaN / 静止 / 包围盒）
│   ├── Audit.java          目录批扫 + 规则汇总
│   ├── Report.java         结论的唯一容器：facts / findings / rows
│   ├── Kinds.java          后缀与内容嗅探
│   ├── SelfTest.java       126 条回归用例（含放置落盘探针 59 条）
│   ├── Json.java           JSON 读写唯一出入口（NaN 合法化、不转义 HTML）
│   ├── McpServer.java      协议门面（stdio JSON-RPC 2.0）
│   └── McpTools.java       工具目录 —— 只搬事实，一条判据都不写
└── out/                全部产物（classes / last-*.log / mcp-session.log / selftest 夹具）
```

## 前置条件（一次即可）

1. 跑过一次 `gradlew build`（或 IDE 的 ModDevGradle sync），使
   `build/moddev/clientLegacyClasspath.txt`、`build/moddev/artifacts/neoforge-*.jar`、
   `build/classes/java/main` 三处齐备；
2. 本机有 `E:\jdk21`（或 `JAVA_HOME`）；
3. **建一个 ASCII 目录联接**：`New-Item -ItemType Junction -Path E:\objdev -Target 'E:\1.21.1obj预览'`。
   仓库路径含中文，而 `javac` 读 `@argfile` 用的是平台字符集，非 ASCII 路径会整条 classpath 变
   `?`（表现为「invalid filename」）。`objtools.ps1` 检测到 `E:\objdev` 就整体走它，
   交给工具链的每个字节都是 ASCII。缺这个联接时会打 `warn> repo path is non-ASCII`。

`objtools.ps1` 自己用 `tools/src` 直接 `javac`（秒级），不走 gradle（`runClient` 要几十秒）。
它同时把 `net/neoforged/fml/loading/FMLEnvironment.java` 编进去当 shim：本机依赖缓存里只有
`loader-4.0.45-sources.jar` 没有二进制，而 patched MC 的 `ResourceLocation` 静态初始化要读
`FMLEnvironment.production`。`capabilities` 的 `environment.fml_environment` 会报告现在用的是
`shim` 还是真 `jar`（值形如 `shim production=true`）——哪天 gradle 把真的 `loader-*.jar` 拉回来，
它会排在 classpath 前面赢过 shim，这一行是唯一能看出区别的地方。

## 命令行用法

```powershell
tools\objtools.ps1 parse <file...> [--pack <dir>] [--anim] [--model <geo.json>] `
    [--preset bb|obj] [--scale F] [--mirror|--no-mirror] [--flip-v|--no-flip-v] `
    [--double-sided] [--dedup off] [--verbose]
tools\objtools.ps1 audit <dir|file...> [--pack <dir>] [--verbose]
tools\objtools.ps1 pair <model> <animation> [--bone N] [--clip N] [--at 0,0.5,1] [--keys] [--table]
tools\objtools.ps1 selftest
tools\objtools.ps1 mcp        # 直接在 stdio 上起服务（调试用，正式接入走 .cmd）
tools\objtools.ps1 prepare    # 只编译 + 写 java 的 argfile，然后退出
```

退出码：`0` 无发现、`1` 有 findings、`2` 用法或环境错。每次运行的原始输出落在
`tools/out/last-<命令>.log`，这是「结论能落盘复查」的凭据。

## `audit` 的过滤与计数口径

一个 mod 工程目录下真正属于本库的模型只有几个，剩下的全是环境噪声。批扫先做三层过滤
再逐文件走解析链，所以剩下的 `err>` 基本都是真问题：

| 键 | 含义 |
|---|---|
| `artifact_dirs_skipped` | 整目录剪掉的构建/运行目录（`build`、`run`、`logs`、`.vscode` 等），并逐条打 `pruned <相对路径>`。**把某个目录直接当目标时不剪**，否则想验 `run/resourcepacks` 的人会被自己的工具挡住 |
| `mirror_files_skipped` | 同一资产在 `src/main/resources` 与 `build/resources/main` 各一份时只留源码那份，否则每条 finding 都被数两遍（构建副本还可能是陈旧的） |
| `vanilla_json_skipped` | 落在 `assets` 布局里、内容嗅探又什么都不像的 `.json`（原版 `parent` 引用、`lang/`、随手放的配置）。判据只看内容不看目录名：带 `elements` 的 `models/*.json` 是并列支持的格式，按位置跳过它等于把真模型一起藏了 |
| `animations_skipped` | `.animation.json` 一律不配对不解析，改走 `pair` |
| `path_not_addressable` | 文件名转不出合法 `ResourceLocation`（逗号、大写、空格一类），跳过该件继续跑。真实语料里碰上的第一件就是它，当时把整批扫直接弄崩了 |
| `parsed` / `parse_failed` | 有没有真正走进解析链。**只有这两个才算「格式读不动」** |
| `clean` | 解析通过且零 finding 的文件数 |

`parsed == models` 而 `errors > 0` 时会补一行 `note>`，说明那些 `err>` 来自资源引用
（贴图没跟着入库之类）而不是格式问题。这三个口径分开前，`parse_failed` 一度把原版
`.json`、存档和 `usercache` 一起算了 47 个，报告长到没人会看。

### 批扫非 Java 布局的语料

整套口径假设资源包是 `assets/<ns>/...`。Bedrock 的 RP（顶层直接是 `models/`、`textures/`，
没有 `assets/`）不满足这个假设，而 `isVanillaJson` 故意只对**在布局里**的 `.json` 做内容过滤
（作者指名的散装文件即使内容不认识也要给判定），于是整包的 `ui/`、`render_controllers/`、
`animation_controllers/` 全被当成模型报 `parse_failed`。这些是预期噪声，不是资产问题；
想只看模型就把目标指到 `<root>/models`。

一次实测基线（`E:\BR_RP`，1892 件，日志 `tools/out/last-audit.log`）：其中 451 件 `.geo.json`，
**430 件零发现**；命中的 21 件分布为 `uv_not_normalized=12`、`suspicious_scale=7`、
`parse_failed=1`（旧版 `geometry.<name>` 顶层布局，见 `docs/ROADMAP.md` 开放问题）、
`path_not_addressable=1`。全包另有 5 件文件名转不出 id（逗号、空格、大写、非 ASCII 各碰上了）。
geo 那 450 行 `no_textured_material` 已降级不计——不降级时「有问题的文件」会是 451/451，
上面这些真信号全部淹掉。

## MCP 服务

### 接入

客户端配置指向 `mcp-server.cmd` 即可（stdio）：

```json
{
  "mcpServers": {
    "objmeshlib-asset-audit": {
      "command": "E:\\objdev\\tools\\mcp-server.cmd",
      "type": "stdio"
    }
  }
}
```

`.cmd` 而不是 `objtools.ps1 mcp`，原因有两个，都是硬的：

- **协议口就是进程 stdout**。让 PowerShell 站在客户端和 JVM 中间，它就成了一层文本渲染器，
  正是这个仓库在日志管道上处处避开的损害类别。`cmd.exe` 直接起 java，管道归 JVM。
- classpath 约 14 KB，超过 `cmd.exe` 8191 字符的命令行长上限，只能走 `java @argfile`。
  所以第一步 `prepare` 写 `tools/out/mcp-args.txt` + `mcp-java.txt`，第二步原样起服务。

### 通道纪律

- 协议报文走 `FileDescriptor.out`，**一行一条 JSON**；其余一切（MC 的 log4j、`[boot]`、
  工具的人类可读行）都走 stderr，并同步镜像到 `tools/out/mcp-session.log`。
- 抢 stdout 的动作发生在 `ToolsMain.dispatch` 判定 `mcp` 的那一刻，**早于任何 MC 类初始化**：
  log4j 的 console appender 绑定的是它创建时的 `System.out`，晚一步那些 `[main/WARN]` 就会
  混进报文里，客户端解析直接崩。这条是冒烟脚本 `json_line` 用例存在的意义。
- `System.out` 被改道之后，工具自己的 `println` 也都落到 stderr，不会再污染协议。

### 失败分两层

| 情况 | 回法 |
|---|---|
| 报文坏了 / 方法不存在 / 参数不是对象 | JSON-RPC `error`：`-32700` / `-32600` / `-32601` / `-32602` / `-32603` |
| 工具跑通了、资源有问题（有 `err>`） | 普通 `result`，`isError: false`，正文里 `verdict: "failed"` |
| 工具跑起来了但这一步做不了（缺参、路径不存在、未知工具名） | 普通 `result`，`isError: true`，正文同样是结构化 JSON |

分层是有意为之：「这个模型有 3 个错」正是调用方要的**结论**，不是通信故障，不该被协议层的
error 吃掉；`isError` 留给「输入本身不成立、给不出结论」那种情况。所以**判资源质量只看
`verdict` / `errors`，不要看 `isError`**。实测同一棵 `examples` 树，`verify_pack` 的
`errors` / `warnings` / `verdict` 与 `objtools.ps1 audit` 的 `err>` / `warn>` 计数及退出码
逐项相同（都是 11 / 4 / failed）——两个门面共用同一个 `Audit`，不允许各数一遍。

## 八个工具

`tools/list` 就是这份目录，顺序固定便于逐轮对比。

| 工具 | 必填参数 | 用途 / 关键输出 |
|---|---|---|
| `capabilities` | — | 环境体检（类是否齐备、FML 来源、Java 版本）、阈值、**规则词表**、工具清单。先调它，否则后面所有结论都可能建立在半坏的 classpath 上 |
| `list_assets` | `root` | 目录里的模型/动画/贴图候选，带后缀分类与内容嗅探。**只读文件头不解析**，适合先摸清范围 |
| `inspect_model` | `file` | 走真实解析链过一遍几何：顶点/三角形/分组/材质/贴图/UV/骨架与绑定 |
| `inspect_animation` | `file`（配 `model` 才有骨架） | 剪辑表、时长/循环/速度、轨道通道，以及动画骨骼名与配对骨架的**差集** |
| `sample_animation` | `model`, `animation` | 逐时刻定格：骨骼姿态、**渲染器真正乘到顶点上的矩阵平移** `model_trans`、逐帧世界包围盒，外加跳变/循环首末缝/常量轨道/NaN 判据。判「动画到底有没有生效」就是这一步 |
| `verify_pack` | `root` 或 `files` | 批量校核 + 按规则汇总，逐项给 `problems[]`（默认只列有问题的项，`detail:"full"` 全列） |
| `compare_assets` | `left`, `right` | A/B 走同一条链路，只回 `changed` 差异键 + 两侧 findings。给 `animation` 时切到采样对比 |
| `run_selftest` | — | 跑工具自带的 126 条回归（解析 / 采样 / 放置落盘）。**怀疑工具本身坏了先调它** |

可选参数在 schema 里都有中文说明；`flip_v` 这类键同时接受下划线与短横线两种写法。

## 输出外形

除 `list_assets` / `compare_assets` 外，每个结果都带同一副骨架：

```json
{
  "tool": "sample_animation",
  "verdict": "ok | failed",
  "errors": 1,
  "warnings": 2,
  "facts":  { "verts": "412", "bounds_size": "1.9,2.4,1.1", "same_skeleton": "true" },
  "findings": [ { "level": "error", "rule": "bone_mismatch", "text": "bone_mismatch [ghost] 在几何骨架里不存在……" } ],
  "rows":   [ ... ]
}
```

- `verdict` 只在出现 `err>` 时为 `failed`；纯 `warn>` 不改判。理由和 `Audit` 的汇总口径一致：
  作者数据里越界 UV 可能是有意的，不能替作者判定意图。
- `rule` 是说明文本里的首个 ASCII 词，与人类日志的 tally **同一个取法**（`Report.Entry`）。
  调用方按规则聚合即可，不必去正则匹配中文。全部规则的含义在 `capabilities.rules` 里列全。
- 规则不会命中「格式本身决定了的结果」：`.geo.json` 里没有贴图路径字段，材质只能是白图，
  所以 `no_textured_material` 对 geo 降级成 `mtl_note` 原始行。不这么做的话，批扫 451 件
  geo 会得到 451 条同样的告警，真正能改的问题反而被埋掉。
- `facts` 与文本日志里的键**同名同值**——这是刻意的：AI 拿到的 JSON 和人翻日志看到的数必须同源，
  否则「日志说 3 个错、JSON 说 2 个错」这种分叉根本解释不清。
- `sample_animation` 另外回 `motions[]`，每段剪辑含 `duration` / `loop` / `frames[]` /
  `boxes[]` / `loop_tail[]`。帧记录里的 `pos`/`rot`/`scale` 是**骨骼局部单位**（geo 的 `position`
  通道按像素约定），`boxes` 是换算成格之后的世界包围盒，两者不可直接比大小。
- 数字里的 `NaN`/`Infinity` 会被写成字符串而不是裸出——它们不是合法 JSON。
- 同一个数在两个门面上键名可以不同：CLI 打 `mat_trans=`，MCP 回 `model_trans`，
  同源不同名，实测逐位一致。
- 拿两次运行的日志做 diff 前先滤掉 `elapsed_ms` 行——那是唯一的非确定字段，其余逐行相同。

## 阈值（`capabilities.thresholds`）

| 键 | 值 | 出处 |
|---|---|---|
| `pose_jump_distance` | 24.0（局部单位） | `AnimSampler.JUMP_DISTANCE` |
| `pose_jump_angle_degrees` | 120.0 | `AnimSampler.JUMP_ANGLE` |
| `loop_gap_distance` | 0.5 | `AnimSampler.LOOP_GAP` |
| `motion_blowup_factor` | 4.0 | `AnimSampler.BLOWUP_FACTOR` |
| `default_frames_per_clip` | 5 | `Pair.DEFAULT_FRAMES` |
| `loop_tail_offset_seconds` | 0.001 | `Pair.LOOP_TAIL` |
| `suspicious_span_cells` | 8.0（格） | `Inspector.SUSPICIOUS_SPAN` |

阈值只在判据类里定义一次，`McpTools` 照抄进 `capabilities`；改判据时两边不会脱钩。

### 四条容易踩的采样语义

- 循环剪辑的 `t = duration` 会被 `resolveTime` **折回 0**，所以那一帧读起来等于起点是正确行为，
  不是「动画没生效」。要量首末缝得另外探 `duration - 0.001`，这就是 `loop_tail[]` 存在的原因。
- 判定用 `play(clip)` → `pause()` → `setTime(t)`：`setTime` 内部立即求值，这样每一帧都是
  定格状态而非推进结果，两次运行的数值可比。
- **打印出来的 `rot` 不等于文件里写的旋转值。** geo 的旋转通道按 `(-x, +y, -z)` 配 ZYX 解旋
  （`GeoAnimationLoader`，与 `GeoJsonParser#geoRotation` 烘焙绑定姿态用的是同一套约定，两者都由
  `.ref/probe/BoneSpaceProbe` 对真实 GeckoLib jar 定案）。所以 `coffin.animation.json` 里 lid 的
  `1.5:[0,0,-50]` 定格到 `t=1.5` 打出来是 `rot=0,0,50`；位置通道不翻转，`[3,-19,0]` 原样出来。
  要拿文件里的原始数值对账，用 `--keys` / `keys: true` 看 `raw clip=… ch=rotation` 那几行，
  别拿打印值反推「作者写反了」。
- **`--clip` 写的是注册键，不是显示名。** `GeoAnimationLoader` 只在名字至少三段时才登记短名别名
  （`animation.model.walk` → `walk`），而 `animation.coffin_open` 只有两段、压根没有 `open` 这个键。
  工具允许「包含」兜底，但只在唯一命中时采纳，并回显 `clip_resolved=open -> animation.coffin_open`；
  多命中直接报 `clip_ambiguous` 要求写全名——替作者判定「哪段是那个 open」正是本库明确不做的猜。

## 自检

```powershell
tools\objtools.ps1 selftest      # 126 条：夹具生成 → 解析 → 采样 → 断言 → 放置落盘
tools\place-check.ps1           # 只跑放置落盘那 59 条（模式 / 归组 / 平移 / 依赖）
tools\mcp-smoke.ps1              # 起一次真实 MCP 会话，22 条断言
```

### 放置探针为什么单独一个 runner

`/objpreview place` 的副本记录（`<存档>/data/objmeshlib/<维度>/<id>/placement.json`）要在真机里
「退出世界再进来」才能验，太慢。`src/net/objmeshlib/internal/client/preview/PlacementStoreChecks.java`
直接坐在被测包里（因此够得着包内可见的 `PlacementStore` / `Entry`，而不是在工具里另抄一份吸附规则），
用临时目录当存档跑往返。`place-check.ps1` 先调 `objtools.ps1 prepare` 把那份拼好的 classpath 借过来，
只把主类换成探针，结果写 `out/last-placement-check.log`，尾行 `[place] failed=0 result=ok` 才算过。

覆盖的是判据而不是外观：`snap` 的 x/z 落格心、y 落格底与负坐标；`block` 副本整组平移后重新贴格心、
不足半格吸回原格，`free` 副本原样走；组只是 settings 里的标签（维度目录下副本数不变）、限长 48、去控制字符、
比较不分大小写；旧记录缺 `placeMode` / `group` 读成 free 散件；依赖文件跟着副本走且落盘路径不含绝对路径；
越界坐标与逃逸路径直接抛，不留一条 `read()` 会默默跳过的记录。

`mcp-smoke.ps1` 覆盖的是「协议层 + 判据层一起通」：首字节必须是 `{`、`tools/list` 有 8 个工具且都带
object schema、`sample_animation` 的帧里必须存在非零 `model_trans`（这就是当年 `m03/m13/m23` 字段
错位被藏住的那条回归）、坏 geo 的 `cubes_outside_bones` 必须以 `rule` 的形式透传回来、
`resources/list` 必须回 `-32601`、非 JSON 行必须回 `-32700`。

脚本本身 ASCII-only，夹具路径 re-base 到 `E:\objdev`：把中文路径经 PowerShell → cmd → java
来回编码一趟，只能证明管道会把路径搞坏（`E:/1.21.1obj预锟斤拷`），证不了任何模型结论。

## 已知边界

- **改了 `tools/src` 之后已连上的服务器不会自动换新判据**。它是长驻 JVM：`objtools.ps1` 每次
  调用自己跑 `prepare`（比对时间戳重编译），而协议服务只在启动那一刻加载一次类。所以验判据
  改动先用 CLI，确认过了再到 IDE 的 MCP 设置里重连一次。
- **不做离线渲染截图**。整条链路无头、不建 GL 上下文；要像素级结论仍然得走游戏内 A/B
  （见 `docs/ROADMAP.md`）。这里只出**可复算的数**。
- 散装文件（不在 `assets/<ns>/...` 布局里）会被硬链接镜像进 `tools/out/stage` 的暂存 pack，
  命名空间固定 `objmeshlib`。这是为了让库的真实解析链能吃到任意路径的文件，不是为了猜 id。
- 每次工具调用都重建 `HeadlessEnv`：env 只是几个 `PathPackResources` 的包装，几乎常数时间，
  而跨调用复用会让「先跑 A 再跑 B」与「只跑 B」的缓存和配对表状态不同。对外部 AI 来说工具必须幂等。
- `warn> 1 classpath entries are still non-ASCII` 指 `neoforge-*-client-extra-*.jar`：
  它没被联接覆盖到，在 ASCII argfile 里会变 `?`。当前所有用例都不依赖那个 jar 的资源，故只是噪声。
- 会话日志 `tools/out/mcp-session.log` 是**追加**的，跨会话混排；要断案请配合当次的
  `[mcp] #N <tool>` 行号读。`tools/out` 整目录可以随时删。
