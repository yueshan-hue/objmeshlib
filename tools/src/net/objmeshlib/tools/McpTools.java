package net.objmeshlib.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.jetbrains.annotations.Nullable;

/**
 * MCP 工具层：把 {@link Inspector} / {@link Pair} / {@link Audit} / {@link AnimSampler} 的既有结论
 * 翻成 JSON。<b>这里一条判据都不写</b>，只搬运事实与 {@code warn>}/{@code err>}。
 *
 * <h2>为什么每次调用重建 {@link HeadlessEnv}</h2>
 * env 只是若干 {@code PathPackResources} 的包装，建它几乎是常数时间；而跨调用复用一份 env
 * 会让「先跑 A 再跑 B」与「只跑 B」的解析结果可能不同（缓存与动画配对表是状态）。
 * 对外部 AI 来说，工具必须是幂等的，所以宁可多建几次。
 *
 * <h2>输出外形</h2>
 * 每个结果都带 {@code verdict}（{@code ok}/{@code failed}）、{@code errors}/{@code warnings}、
 * {@code facts}（与文本日志同名同值的键）和 {@code findings}（{@code level}+{@code rule}+{@code text}）。
 * 规则名单列出来，调用方就能按规则聚合，而不必去正则匹配中文说明。
 */
final class McpTools {
    /** 暴露给外部的工具名；顺序即 {@code tools/list} 顺序，稳定便于逐轮对比。 */
    private static final List<String> NAMES = List.of("capabilities", "list_assets", "inspect_model",
            "inspect_animation", "sample_animation", "verify_pack", "compare_assets", "run_selftest");
    /** 逐项报告里默认回传的键，其余明细留 {@code detail=full}。 */
    private static final Set<String> KEY_FACTS = Set.of("id", "parser", "verts", "tris", "groups",
            "materials", "mesh_bones", "embedded_clips", "emb_bones", "bounds_size", "bounds_radius",
            "elapsed_ms", "missing", "file", "animation", "model", "same_skeleton", "bone_gap",
            "anim_declared_bones", "skeleton_bones", "skeleton_names", "clips", "bones", "format");
    private static final int LIST_LIMIT = 400;

    private final Path work;
    private final Path stage;
    private final LogSink sink;
    private final PrintStream log;
    private int calls;

    McpTools(Path work, Path stage, LogSink sink, PrintStream log) {
        this.work = work;
        this.stage = stage;
        this.sink = sink;
        this.log = log;
    }

    List<String> names() {
        return NAMES;
    }

    /** 进程收束时的收尾；env 都是逐调用建的，所以这里只记账。 */
    void shutdown() {
        this.log.println("[mcp] calls=" + this.calls);
    }

    // ------------------------------------------------------------------
    // 目录（tools/list）
    // ------------------------------------------------------------------

    JsonObject catalog() {
        JsonArray tools = Json.array();
        tools.add(tool("capabilities",
                "自检：类是否齐备（MC/库/gson/joml/FML 来源）、Java 版本、工作目录、判据阈值与规则词表。"
                        + "外部 AI 应先调一次，用它判断后续结论可不可信。",
                objectSchema(Map.of(), List.of())));
        tools.add(tool("list_assets",
                "列目录里的模型/动画/贴图候选，带后缀分类与内容嗅探。只读文件头，不解析，适合先摸清范围。",
                objectSchema(Map.of("root", prop("string", "要扫描的目录（资源包根、mod 的 resources 或任意目录）"),
                        "include_textures", prop("boolean", "是否一并列 .png，默认 true")),
                        List.of("root"))));
        tools.add(tool("inspect_model",
                "按库的真实解析链过一遍几何文件：顶点/三角形/分组/材质/贴图/UV/骨架与绑定，输出全部判据。",
                objectSchema(Map.of("file", prop("string", "模型文件绝对路径（.geo.json/.bbmodel/.obj/.json）"),
                        "pack", prop("string", "资源包根（含 assets/）；不给则自动向上找 assets，散装文件会镜像进暂存 pack"),
                        "preset", prop("string", "解析预设 bb|obj；不给就走解析器自己的默认值"),
                        "scale", prop("number", "覆盖解析缩放"),
                        "mirror", prop("boolean", "是否转 Minecraft 空间"),
                        "flip_v", prop("boolean", "UV 的 V 是否翻转"),
                        "double_sided", prop("boolean", "双面渲染"),
                        "verbose", prop("boolean", "附带分组明细与顶点样本"),
                        "rows", prop("boolean", "附带逐行明细表（人类日志里那些对齐行）")),
                List.of("file"))));
        tools.add(tool("inspect_animation",
                "解析动画文件本身：剪辑表、时长/循环/速度、轨道通道，以及骨骼名与配对骨架的差集。",
                objectSchema(Map.of("file", prop("string", "动画文件绝对路径"),
                        "model", prop("string", "配对几何；GeckoLib 路线的骨架在几何里，不给就只能看原始轨道"),
                        "pack", prop("string", "资源包根"),
                        "verbose", prop("boolean", "逐轨道列出关键帧数与通道"),
                        "rows", prop("boolean", "附带逐行明细表")),
                List.of("file"))));
        tools.add(tool("sample_animation",
                "逐时刻定格采样：骨骼姿态、渲染器真正乘到顶点上的矩阵平移、逐帧世界包围盒，"
                        + "外加跳变/循环首末缝/常量轨道/NaN 判据。这是判「动画到底有没有生效」的那一步。",
                objectSchema(Map.ofEntries(
                        Map.entry("model", prop("string", "几何文件绝对路径")),
                        Map.entry("animation", prop("string", "动画文件绝对路径")),
                        Map.entry("clip", prop("string", "剪辑名或片段；不给就采全部剪辑")),
                        Map.entry("bone", prop("string", "只采某根骨骼；不给采动画声明的全部骨骼")),
                        Map.entry("times", prop("array", "采样时刻（秒）数组或逗号串，如 [0,0.5,1]；不给按 5 帧均分")),
                        Map.entry("bounds", prop("boolean", "是否逐帧算世界包围盒，默认 true")),
                        Map.entry("keys", prop("boolean", "附带原始 JSON 关键帧表（对账 -x,+y,-z 约定时用）")),
                        Map.entry("table", prop("boolean", "输出逐骨骼矩阵表；开了就没有结构化帧记录，只给人看")),
                        Map.entry("frame_limit", prop("integer", "单次回传的帧数上限，0 表示不限")),
                        Map.entry("rows", prop("boolean", "附带逐行明细表（跳变/循环缝的原始行）")),
                        Map.entry("pack", prop("string", "资源包根"))),
                List.of("model", "animation"))));
        tools.add(tool("verify_pack",
                "批量校核：把整个目录过一遍真实解析链，按规则汇总命中数，并逐项给出结论。",
                objectSchema(Map.of("root", prop("string", "目录；与 files 二选一"),
                        "files", prop("array", "文件绝对路径数组"),
                        "pack", prop("string", "额外资源包根，可影响贴图能否命中"),
                        "detail", prop("string", "full 则逐项回传完整事实表"),
                        "verbose", prop("boolean", "逐项打印到服务日志")),
                List.of())));
        tools.add(tool("compare_assets",
                "A/B 对比：两个模型（可选同一动画）分别走同一条链路，只回差异键。改完资源想知道「哪里变了」用它。",
                objectSchema(Map.of("left", prop("string", "A 侧文件绝对路径"),
                        "right", prop("string", "B 侧文件绝对路径"),
                        "animation", prop("string", "两侧共用的动画文件；给了就走采样对比"),
                        "bone", prop("string", "采样骨骼过滤"),
                        "times", prop("array", "采样时刻"),
                        "pack", prop("string", "资源包根")),
                List.of("left", "right"))));
        tools.add(tool("run_selftest",
                "跑工具自带的全部回归用例（条数看返回里的 passed+failed），确认「无头链路真的在用仓库里的库」。怀疑工具本身坏时先调它。",
                objectSchema(Map.of(), List.of())));
        JsonObject result = Json.object();
        result.add("tools", tools);
        return result;
    }

    private static JsonObject tool(String name, String description, JsonObject inputSchema) {
        JsonObject tool = Json.object();
        tool.addProperty("name", name);
        tool.addProperty("description", description);
        tool.add("inputSchema", inputSchema);
        return tool;
    }

    private static JsonObject objectSchema(Map<String, JsonObject> properties, List<String> required) {
        JsonObject schema = Json.object();
        schema.addProperty("type", "object");
        JsonObject props = Json.object();
        for (Map.Entry<String, JsonObject> entry : properties.entrySet()) {
            props.add(entry.getKey(), entry.getValue());
        }
        schema.add("properties", props);
        if (!required.isEmpty()) {
            schema.add("required", Json.strings(required));
        }
        schema.addProperty("additionalProperties", false);
        return schema;
    }

    private static JsonObject prop(String type, String description) {
        JsonObject schema = Json.object();
        schema.addProperty("type", type);
        schema.addProperty("description", description);
        return schema;
    }

    // ------------------------------------------------------------------
    // 分派
    // ------------------------------------------------------------------

    JsonElement call(String name, JsonObject args) throws IOException {
        this.calls++;
        this.log.println("[mcp] #" + this.calls + " " + name);
        return switch (name) {
            case "capabilities" -> capabilities();
            case "list_assets" -> listAssets(args);
            case "inspect_model" -> inspect(args, true);
            case "inspect_animation" -> inspect(args, false);
            case "sample_animation" -> sampleAnimation(args);
            case "verify_pack" -> verifyPack(args);
            case "compare_assets" -> compareAssets(args);
            case "run_selftest" -> runSelfTest();
            default -> throw new McpServer.ToolFailure(badRequest(name,
                    "没有这个工具；可用 " + NAMES));
        };
    }

    // ------------------------------------------------------------------
    // 各工具
    // ------------------------------------------------------------------

    private JsonObject capabilities() {
        Report boot = new Report("boot", this.log);
        boolean ok = ToolsMain.environment(boot);
        boot.line("work", this.work);
        boot.line("java", System.getProperty("java.version"));
        boot.line("cwd", Paths.get("").toAbsolutePath());
        JsonObject json = verdict("capabilities");
        json.addProperty("environment_ok", ok);
        json.addProperty("protocol_version", McpServer.protocolVersion());
        json.addProperty("server", McpServer.serverName());
        json.addProperty("server_version", McpServer.serverVersion());
        json.add("environment", facts(boot));
        json.add("thresholds", thresholds());
        json.add("rules", rules());
        json.add("tools", Json.strings(NAMES));
        if (!ok) {
            json.addProperty("hint", "类不齐：先跑 gradlew compileJava 与 ModDevGradle 的 sync，"
                    + "否则所有结论都不可信");
        }
        return json;
    }

    /** 阈值只在 {@link AnimSampler} 一处定义，这里照抄，避免词表与实际判据脱钩。 */
    private static JsonObject thresholds() {
        JsonObject json = Json.object();
        json.addProperty("pose_jump_distance", AnimSampler.JUMP_DISTANCE);
        json.addProperty("pose_jump_angle_degrees", AnimSampler.JUMP_ANGLE);
        json.addProperty("loop_gap_distance", AnimSampler.LOOP_GAP);
        json.addProperty("motion_blowup_factor", AnimSampler.BLOWUP_FACTOR);
        json.addProperty("default_frames_per_clip", Pair.DEFAULT_FRAMES);
        json.addProperty("loop_tail_offset_seconds", Pair.LOOP_TAIL);
        json.addProperty("suspicious_span_cells", Inspector.SUSPICIOUS_SPAN);
        return json;
    }

    /** 规则词表：调用方拿到 {@code rule} 名后不必再猜中文说明是什么意思。 */
    private static JsonObject rules() {
        Map<String, String> rules = new LinkedHashMap<>();
        rules.put("no_parser", "error：后缀不在库支持的格式内，游戏里根本不会被认领");
        rules.put("path_not_addressable", "error：磁盘文件名转不出合法 ResourceLocation，本轮跳过");
        rules.put("audit_item_failed", "error：该文件处理时抛出未预期异常，批扫已跳过并继续");
        rules.put("parse_failed", "error：解析器抛异常");
        rules.put("animation_as_model", "warn：动画后缀却按模型解析，会落到 VanillaJsonFormatParser");
        rules.put("not_bulk_discoverable", "warn：该 id 不会被 discover() 自动认领，使用方必须逐个 register()");
        rules.put("empty_mesh", "error：顶点数 0，渲染器什么都不画");
        rules.put("non_finite_vertices", "error：顶点含 NaN/Inf，游戏内整模消失");
        rules.put("index_out_of_range", "error：索引越界");
        rules.put("all_normals_zero", "warn：法线全零，光照走默认值");
        rules.put("zero_normals", "warn：部分法线为零");
        rules.put("suspicious_scale", "warn：包围盒过大，疑似像素当格用");
        rules.put("cubes_outside_bones", "error：cubes 挂在 geometry 顶层，解析器只认 bones[].cubes[]");
        rules.put("texture_missing", "error：材质引用的贴图不在资源包里");
        rules.put("no_textured_material", "warn：全部材质无贴图，游戏内是纯色（geo.json 不命中：该格式无贴图字段，属格式边界）");
        rules.put("uv_not_normalized", "warn：UV 超出 0..1，与库约定不符");
        rules.put("uv_out_of_sheet", "warn：归一化口径下越出血，会采样到相邻像素");
        rules.put("bone_mismatch", "error：动画或分组引用的骨骼不在骨架里，游戏内被静默忽略");
        rules.put("partner_model_failed", "error：配对几何本身解析失败");
        rules.put("no_partner_model", "warn：没给配对几何，GeckoLib 路线拿不到骨架");
        rules.put("anim_load_failed", "error：动画加载抛异常");
        rules.put("anim_unresolved", "error：动画解析返回 null（文件缺失或骨架不可得）");
        rules.put("no_clips", "error/warn：解析成功但没有可用剪辑");
        rules.put("clip_not_found", "error：给的剪辑名不在文件里");
        rules.put("clip_ambiguous", "error：剪辑名片段同时命中多段，需要写全名");
        rules.put("bone_not_in_skeleton", "error：--bone 指定的骨骼不在骨架里");
        rules.put("no_tracks", "warn：选中剪辑里没有可用轨道，多半骨骼名对不上");
        rules.put("non_finite_pose", "error：某帧姿态含 NaN/Inf");
        rules.put("pose_jump", "warn：相邻采样点位移或角度超阈值（采样太稀也会触发）");
        rules.put("track_constant", "warn：轨道存在但整段值不动");
        rules.put("loop_open", "warn：循环首末没接上，回到起点会弹一下");
        rules.put("world_box_non_finite", "error：变换后的顶点含 NaN");
        rules.put("motion_blowup", "warn：动画后包围盒相对绑定态放大过多");
        rules.put("classpath_incomplete", "error：MC 或库的类缺失，本轮结论不可信");
        JsonObject json = Json.object();
        for (Map.Entry<String, String> entry : rules.entrySet()) {
            json.addProperty(entry.getKey(), entry.getValue());
        }
        return json;
    }

    private JsonObject listAssets(JsonObject args) throws IOException {
        Path root = requiredDir("list_assets", args, "root");
        boolean textures = Json.bool(args, "include_textures", true);
        List<Path> claimable = Audit.collect(List.of(root));
        Map<String, Integer> byKind = new TreeMap<>();
        JsonArray items = Json.array();
        int index = 0;
        for (Path file : claimable) {
            String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
            String kind = Kinds.isAnimationPath(name) ? "animation" : Kinds.sniff(file);
            byKind.merge(kind, 1, Integer::sum);
            if (index++ >= LIST_LIMIT) {
                continue;
            }
            JsonObject item = Json.object();
            item.addProperty("file", display(root, file));
            item.addProperty("kind", kind);
            item.addProperty("suffix", Kinds.suffixOf(name));
            item.addProperty("size", Files.size(file));
            item.addProperty("bulk_discoverable", Kinds.bulkDiscoverableBySuffix(name));
            items.add(item);
        }
        JsonObject json = verdict("list_assets");
        json.addProperty("root", root.toString());
        json.addProperty("count", claimable.size());
        json.addProperty("truncated", claimable.size() > LIST_LIMIT);
        json.add("by_kind", counts(byKind));
        json.add("files", items);
        if (textures) {
            json.add("textures", textureList(root));
        }
        json.addProperty("note", "只做了后缀分类与内容嗅探，未解析；逐个判定请用 inspect_model");
        return json;
    }

    private JsonArray textureList(Path root) throws IOException {
        List<Path> pngs = new ArrayList<>();
        try (var stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".png"))
                    .sorted()
                    .forEach(pngs::add);
        }
        JsonArray array = Json.array();
        int index = 0;
        for (Path png : pngs) {
            if (index++ >= LIST_LIMIT) {
                break;
            }
            JsonObject item = Json.object();
            item.addProperty("file", display(root, png));
            item.addProperty("size", Files.size(png));
            array.add(item);
        }
        return array;
    }

    private JsonObject inspect(JsonObject args, boolean model) throws IOException {
        String tool = model ? "inspect_model" : "inspect_animation";
        Path file = requiredFile(tool, args, "file");
        Path pack = optionalPath(args, "pack");
        Report rep = new Report(tool, this.log);
        HeadlessEnv env = ToolsMain.envFor(List.of(file), pack == null ? List.of() : List.of(pack), this.stage);
        try {
            Inspector inspector = new Inspector(env, this.stage, Json.bool(args, "verbose", false), this.sink);
            if (model) {
                inspector.model(file, pack, ToolsMain.buildOptions(new Args(args)), rep);
            } else {
                inspector.animation(file, pack, optionalPath(args, "model"), rep);
            }
            this.sink.drainLibraryLines(rep);
        } finally {
            env.close();
        }
        JsonObject json = report(rep, Json.bool(args, "rows", false));
        json.addProperty("tool", tool);
        return json;
    }

    private JsonObject sampleAnimation(JsonObject args) throws IOException {
        Path model = requiredFile("sample_animation", args, "model");
        Path animation = requiredFile("sample_animation", args, "animation");
        Path pack = optionalPath(args, "pack");
        Report rep = new Report("sample_animation", this.log);
        HeadlessEnv env = ToolsMain.envFor(List.of(model, animation),
                pack == null ? List.of() : List.of(pack), this.stage);
        Pair pair = new Pair(env, this.stage);
        try {
            pair.run(model, animation, pack, Json.string(args, "clip"), Json.string(args, "bone"),
                    Json.times(args, "times"), Json.bool(args, "keys", false), Json.bool(args, "table", false),
                    Json.bool(args, "bounds", true), rep);
            AnimSampler.check(pair.motions(), rep);
            this.sink.drainLibraryLines(rep);
        } finally {
            env.close();
        }
        JsonObject json = report(rep, Json.bool(args, "rows", false));
        json.addProperty("tool", "sample_animation");
        json.add("motions", motions(pair.motions(), Json.integer(args, "frame_limit", 0)));
        json.addProperty("unit_note", "pos/rot/scale 是骨骼局部单位（geo 的 position 通道按像素约定），"
                + "boxes 是换算成格之后的世界包围盒，两者不可直接比大小");
        return json;
    }

    private JsonObject verifyPack(JsonObject args) throws IOException {
        List<Path> targets = new ArrayList<>();
        Path root = optionalPath(args, "root");
        if (root != null) {
            targets.add(root);
        }
        JsonElement files = args.get("files");
        if (files != null && files.isJsonArray()) {
            for (JsonElement element : files.getAsJsonArray()) {
                targets.add(Paths.get(element.getAsString()).toAbsolutePath().normalize());
            }
        }
        if (targets.isEmpty()) {
            throw new McpServer.ToolFailure(badRequest("verify_pack", "需要 root 目录或 files 数组"));
        }
        for (Path target : targets) {
            if (!Files.exists(target)) {
                throw new McpServer.ToolFailure(badRequest("verify_pack", "目标不存在: " + target));
            }
        }
        Path pack = optionalPath(args, "pack");
        boolean full = "full".equals(Json.string(args, "detail"));
        Audit audit = new Audit(this.stage, Json.bool(args, "verbose", false), this.log, this.sink);
        int errors = audit.run(targets, pack == null ? List.of() : List.of(pack));
        Audit.Result result = audit.result();
        JsonObject json = report(result.summary(), false);
        // 汇总 report 自己一条 err> 都没有，错全挂在逐项报告上。直接沿用它的结论就会出现
        // 「errors=11 却 verdict=ok」，跟同一条树的 CLI exit=1 分叉——两套口径正是这层门面
        // 声称要消除的东西，所以这里按 CLI 的退出码规则重算，不另立判据。
        int warnings = 0;
        for (Audit.Item item : result.items()) {
            warnings += item.report().warnings();
        }
        json.addProperty("verdict", errors > 0 ? "failed" : "ok");
        json.addProperty("errors", errors);
        json.addProperty("warnings", warnings);
        json.addProperty("tool", "verify_pack");
        JsonArray items = Json.array();
        for (Audit.Item item : result.items()) {
            boolean clean = item.report().findings().isEmpty();
            if (clean && !full) {
                continue;
            }
            JsonObject entry = report(item.report(), false);
            entry.addProperty("file", item.name());
            entry.add("facts", full ? facts(item.report()) : keyFacts(item.report()));
            items.add(entry);
        }
        json.add("problems", items);
        json.addProperty("problem_count", items.size());
        json.addProperty("scanned_models", result.models());
        return json;
    }

    private JsonObject compareAssets(JsonObject args) throws IOException {
        Path left = requiredFile("compare_assets", args, "left");
        Path right = requiredFile("compare_assets", args, "right");
        Path animation = optionalPath(args, "animation");
        Path pack = optionalPath(args, "pack");
        boolean sampling = animation != null;
        Report leftReport = runOne(left, animation, pack, args, sampling, "left");
        Report rightReport = runOne(right, animation, pack, args, sampling, "right");
        JsonObject json = verdict("compare_assets");
        json.addProperty("mode", sampling ? "sample" : "inspect");
        json.add("changed", diffFacts(leftReport, rightReport));
        json.add("left_only", onlyKeys(leftReport, rightReport));
        json.add("right_only", onlyKeys(rightReport, leftReport));
        json.add("left", findingsOf(leftReport));
        json.add("right", findingsOf(rightReport));
        json.addProperty("same_findings", leftReport.findings().size() == rightReport.findings().size()
                && leftReport.errors() == rightReport.errors() && leftReport.warnings() == rightReport.warnings());
        return json;
    }

    /** 对比用的单次运行：静默 Report，只留结构化副本。 */
    private Report runOne(Path file, @Nullable Path animation, @Nullable Path pack, JsonObject args,
            boolean sampling, String side) throws IOException {
        Report rep = new Report("compare_" + side, null);
        List<Path> inputs = animation == null ? List.of(file) : List.of(file, animation);
        HeadlessEnv env = ToolsMain.envFor(inputs, pack == null ? List.of() : List.of(pack), this.stage);
        try {
            if (sampling) {
                Pair pair = new Pair(env, this.stage);
                pair.run(file, animation, pack, Json.string(args, "clip"), Json.string(args, "bone"),
                        Json.times(args, "times"), false, false, true, rep);
                AnimSampler.check(pair.motions(), rep);
            } else if (Kinds.isAnimationPath(file.getFileName().toString().toLowerCase(Locale.ROOT))) {
                new Inspector(env, this.stage, false, this.sink).animation(file, pack, null, rep);
            } else {
                new Inspector(env, this.stage, false, this.sink).model(file, pack,
                        ToolsMain.buildOptions(new Args(args)), rep);
            }
            this.sink.drainLibraryLines(rep);
        } finally {
            env.close();
        }
        return rep;
    }

    private JsonObject runSelfTest() throws IOException {
        SelfTest test = new SelfTest(this.log);
        int failed = test.run(this.work.resolve("selftest"));
        JsonObject json = verdict("run_selftest");
        json.addProperty("passed", test.passed());
        json.addProperty("failed", failed);
        json.add("failed_cases", Json.strings(test.failedCases()));
        json.addProperty("verdict", failed == 0 ? "ok" : "failed");
        return json;
    }

    // ------------------------------------------------------------------
    // 结构化搬运
    // ------------------------------------------------------------------

    /** 一段剪辑的采样结果。帧与包围盒都按时间序，调用方不必再排。 */
    private static JsonArray motions(List<Pair.Motion> list, int frameLimit) {
        JsonArray clips = Json.array();
        int budget = frameLimit <= 0 ? Integer.MAX_VALUE : frameLimit;
        for (Pair.Motion motion : list) {
            JsonObject clip = Json.object();
            clip.addProperty("clip", motion.clip());
            clip.add("duration", Json.num(motion.duration()));
            clip.addProperty("loop", motion.loop());
            JsonArray frames = Json.array();
            for (Pair.Frame frame : motion.frames()) {
                if (budget <= 0) {
                    break;
                }
                budget--;
                frames.add(frameJson(frame));
            }
            clip.add("frames", frames);
            JsonArray boxes = Json.array();
            for (Pair.WorldBox box : motion.boxes()) {
                JsonObject json = Json.object();
                json.add("t", Json.num(box.time()));
                json.add("min", Json.vec(box.min()));
                json.add("max", Json.vec(box.max()));
                json.addProperty("finite", box.finite());
                boxes.add(json);
            }
            clip.add("boxes", boxes);
            JsonArray tail = Json.array();
            for (Pair.Frame frame : motion.loopTail()) {
                tail.add(frameJson(frame));
            }
            clip.add("loop_tail", tail);
            clips.add(clip);
        }
        return clips;
    }

    private static JsonObject frameJson(Pair.Frame frame) {
        JsonObject json = Json.object();
        json.addProperty("clip", frame.clip());
        json.add("t", Json.num(frame.time()));
        json.addProperty("bone", frame.bone());
        json.add("pos", Json.vec(frame.translation()));
        json.add("rot", Json.vec(frame.eulerDegrees()));
        json.add("scale", Json.vec(frame.scale()));
        json.add("model_trans", Json.vec(frame.modelTranslation()));
        json.addProperty("finite", frame.finite());
        return json;
    }

    private JsonObject report(Report rep, boolean includeRows) {
        JsonObject json = verdict(rep.tag());
        if (!rep.ok()) {
            json.addProperty("verdict", "failed");
        }
        json.addProperty("errors", rep.errors());
        json.addProperty("warnings", rep.warnings());
        json.add("facts", facts(rep));
        json.add("findings", findingsOf(rep));
        if (includeRows) {
            json.add("rows", rowsOf(rep));
        }
        return json;
    }

    private static JsonObject verdict(String tag) {
        JsonObject json = Json.object();
        json.addProperty("tool", tag);
        json.addProperty("verdict", "ok");
        return json;
    }

    private static JsonObject facts(Report rep) {
        JsonObject json = Json.object();
        for (Map.Entry<String, String> entry : rep.facts().entrySet()) {
            json.addProperty(entry.getKey(), entry.getValue());
        }
        return json;
    }

    private static JsonObject keyFacts(Report rep) {
        JsonObject json = Json.object();
        for (Map.Entry<String, String> entry : rep.facts().entrySet()) {
            if (KEY_FACTS.contains(entry.getKey())) {
                json.addProperty(entry.getKey(), entry.getValue());
            }
        }
        return json;
    }

    private static JsonArray findingsOf(Report rep) {
        JsonArray array = Json.array();
        for (Report.Entry entry : rep.findings()) {
            array.add(finding(entry));
        }
        return array;
    }

    private static JsonArray rowsOf(Report rep) {
        JsonArray array = Json.array();
        for (Report.Entry entry : rep.rows()) {
            array.add(finding(entry));
        }
        return array;
    }

    /** {@code rule} 是首个 ASCII 词，与 {@link Report} 的 tally 取法一致。 */
    private static JsonObject finding(Report.Entry entry) {
        JsonObject json = Json.object();
        json.addProperty("level", entry.level());
        json.addProperty("rule", ruleOf(entry.text()));
        json.addProperty("text", entry.text());
        return json;
    }

    private static String ruleOf(String text) {
        int end = 0;
        while (end < text.length()) {
            char c = text.charAt(end);
            boolean allowed = c == '_' || c == '-' || (c < 128 && Character.isLetterOrDigit(c));
            if (!allowed) {
                break;
            }
            end++;
        }
        return end == 0 ? "info" : text.substring(0, end);
    }

    /** 两边都有但值不同的键；同名同值的键不占篇幅。 */
    private static JsonObject diffFacts(Report left, Report right) {
        JsonObject changed = Json.object();
        for (Map.Entry<String, String> entry : left.facts().entrySet()) {
            String other = right.facts().get(entry.getKey());
            if (other == null) {
                continue;
            }
            if (!other.equals(entry.getValue())) {
                JsonObject pair = Json.object();
                pair.addProperty("left", entry.getValue());
                pair.addProperty("right", other);
                changed.add(entry.getKey(), pair);
            }
        }
        return changed;
    }

    private static JsonArray onlyKeys(Report from, Report other) {
        JsonArray keys = Json.array();
        for (String key : from.facts().keySet()) {
            if (!other.facts().containsKey(key)) {
                keys.add(key);
            }
        }
        return keys;
    }

    private static JsonObject counts(Map<String, Integer> values) {
        JsonObject json = Json.object();
        for (Map.Entry<String, Integer> entry : values.entrySet()) {
            json.addProperty(entry.getKey(), entry.getValue().longValue());
        }
        return json;
    }

    private static String display(Path root, Path file) {
        Path absolute = file.toAbsolutePath().normalize();
        Path base = root.toAbsolutePath().normalize();
        return absolute.startsWith(base) ? base.relativize(absolute).toString().replace('\\', '/')
                : absolute.toString().replace('\\', '/');
    }

    private static JsonObject badRequest(String tool, String message) {
        JsonObject json = Json.object();
        json.addProperty("tool", tool);
        json.addProperty("verdict", "failed");
        json.addProperty("error", "bad_request");
        json.addProperty("message", message);
        return json;
    }

    /**
     * 参数缺失回 {@code bad_request}，路径不存在回 {@code path_not_found}，都是结构化的。
     * 抛异常带堆栈虽然也能过 {@code isError}，但 {@code McpServer.onCall} 那些行号对程序没有信息量，
     * 反而把该补哪个键这一条真正有用的信息埋了。
     */
    private static String requiredText(String tool, JsonObject args, String key) {
        String raw = Json.string(args, key);
        if (raw == null || raw.isBlank()) {
            throw new McpServer.ToolFailure(badRequest(tool, "缺少必填参数 " + key));
        }
        return raw;
    }

    private static Path requiredFile(String tool, JsonObject args, String key) {
        Path path = Paths.get(requiredText(tool, args, key)).toAbsolutePath().normalize();
        if (!Files.isRegularFile(path)) {
            throw new McpServer.ToolFailure(missingFile(key, path, "给绝对路径；目录请先用 list_assets"));
        }
        return path;
    }

    private static Path requiredDir(String tool, JsonObject args, String key) {
        Path path = Paths.get(requiredText(tool, args, key)).toAbsolutePath().normalize();
        if (!Files.isDirectory(path)) {
            throw new McpServer.ToolFailure(missingFile(key, path, "这个工具要的是目录"));
        }
        return path;
    }

    private static JsonObject missingFile(String key, Path path, String hint) {
        JsonObject json = Json.object();
        json.addProperty("verdict", "failed");
        json.addProperty("error", "path_not_found");
        json.addProperty("parameter", key);
        json.addProperty("path", path.toString().replace('\\', '/'));
        json.addProperty("hint", hint);
        return json;
    }

    @Nullable
    private static Path optionalPath(JsonObject args, String key) {
        String raw = Json.string(args, key);
        return raw == null || raw.isBlank() ? null : Paths.get(raw).toAbsolutePath().normalize();
    }

    /**
     * 让 {@link ToolsMain#buildOptions} 直接吃 JSON 参数，几何开关就只有一份实现。
     *
     * <p>键名同时接受下划线与短横线：CLI 习惯了 {@code --flip-v}，JSON 里写 {@code flip_v}
     * 更好拼，两条都得能调。
     */
    private static final class Args implements ToolsMain.Flags {
        private final JsonObject values;

        Args(JsonObject values) {
            this.values = values;
        }

        @Override
        public boolean has(String name) {
            return lookup(name) != null;
        }

        @Override
        public @Nullable String string(String name) {
            JsonElement element = lookup(name);
            return element == null ? null : element.getAsString();
        }

        @Nullable
        private JsonElement lookup(String name) {
            JsonElement hit = peek(name);
            if (hit != null) {
                return hit;
            }
            hit = peek(name.replace('_', '-'));
            return hit != null ? hit : peek(name.replace('-', '_'));
        }

        @Nullable
        private JsonElement peek(String key) {
            JsonElement element = this.values.get(key);
            return element == null || element.isJsonNull() ? null : element;
        }
    }
}
