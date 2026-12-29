package net.objmeshlib.tools;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import net.objmeshlib.api.ObjParseOptions;
import org.jetbrains.annotations.Nullable;

/**
 * 离线校验台的入口。
 *
 * <h2>为什么不做成 gradle 子工程</h2>
 * 主工程的 {@code runClient} 要几十秒，而工具的目标是「改完解析器立刻看结果」。
 * 这里直接用 {@code javac}/{@code java} 跑，classpath 由 {@code objtools.ps1} 从
 * ModDevGradle 已经生成好的产物里拼出来。代价是要自己检查环境，所以下面那几行
 * {@code [boot]} 输出是刻意保留的：工具报错时，第一件要确认的事永远是「类到底齐不齐」，
 * 而不是让人去猜是不是解析器坏了。
 *
 * <h2>退出码</h2>
 * {@code 0} 全部合格，{@code 1} 有 {@code err>}（含审计失败），{@code 2} 用法或环境错误。
 * 只有这两类失败有区别，脚本才能把「环境没配好」和「资源有问题」分开处理。
 */
public final class ToolsMain {
    private static final int EX_OK = 0;
    private static final int EX_FAILED = 1;
    private static final int EX_USAGE = 2;

    public static void main(String[] args) {
        System.exit(dispatch(args, System.out));
    }

    static int dispatch(String[] args, PrintStream out) {
        if (args.length == 0) {
            usage(out);
            return EX_USAGE;
        }
        String command = args[0].toLowerCase(java.util.Locale.ROOT);
        if (command.equals("help") || command.equals("--help") || command.equals("-h")) {
            usage(out);
            return EX_OK;
        }
        // MCP 的 stdout 是协议口，一行噪声报文都不能有。
        // 重定向必须早于本方法里的每一次 MC 类加载：log4j 的 console appender 绑的是它创建那一刻
        // 的 System.out（实测：晚一步 {@code [13:13:23] [main/WARN]:} 就直接落在协议口上），
        // 而 checkClasspath / LogSink.attach 都会触发它初始化。
        boolean machine = command.equals("mcp");
        if (machine) {
            System.setOut(System.err);
        }
        PrintStream human = machine ? System.err : out;
        Report boot = new Report("boot", human);
        if (!checkClasspath(boot)) {
            return EX_USAGE;
        }
        Opts opts;
        Path work = workDir();
        Path stage = work.resolve("stage");
        try {
            Files.createDirectories(stage);
        } catch (IOException e) {
            boot.error("stage_dir_unavailable " + stage + ": " + e.getMessage());
            return EX_USAGE;
        }
        boot.line("work", work);
        boot.line("java", System.getProperty("java.version"));
        LogSink sink = new LogSink();
        sink.attach();
        if (sink.note() != null) {
            boot.raw("log_capture=" + sink.note());
        } else {
            boot.raw("log_capture=attached");
        }
        try {
            opts = new Opts(args, 1);
            return switch (command) {
                case "parse" -> parse(opts, human, stage, sink);
                case "audit" -> audit(opts, human, stage, sink);
                case "pair" -> pair(opts, human, stage, sink);
                case "selftest" -> selftest(opts, human, work, sink);
                case "mcp" -> mcp(work, stage, sink);
                default -> {
                    usage(human);
                    yield EX_USAGE;
                }
            };
        } catch (UsageError | IllegalArgumentException e) {
            human.println("[usage] err> " + e.getMessage());
            return EX_USAGE;
        } catch (IOException e) {
            human.println("[io] err> " + e.getClass().getName() + ": " + e.getMessage());
            return EX_USAGE;
        }
    }

    // ------------------------------------------------------------------
    // 命令
    // ------------------------------------------------------------------

    private static int parse(Opts opts, PrintStream out, Path stage, LogSink sink) throws IOException {
        List<Path> files = opts.files();
        if (files.isEmpty()) {
            throw new UsageError("parse 需要至少一个文件");
        }
        boolean asAnimation = opts.bool("anim");
        ObjParseOptions options = buildOptions(opts);
        Report rep = new Report("parse", out);
        HeadlessEnv env = envFor(files, opts.packs(), stage);
        try {
            Inspector inspector = new Inspector(env, stage, opts.bool("verbose"), sink);
            Path partner = opts.path("model");
            for (Path file : files) {
                rep.line("-----", file.getFileName());
                if (asAnimation || Kinds.isAnimationPath(file.getFileName().toString().toLowerCase(java.util.Locale.ROOT))) {
                    inspector.animation(file, opts.pack(), partner, rep);
                } else {
                    inspector.model(file, opts.pack(), options, rep);
                }
            }
            sink.drainLibraryLines(rep);
            rep.finish();
        } finally {
            env.close();
        }
        return rep.errors() == 0 ? EX_OK : EX_FAILED;
    }

    private static int audit(Opts opts, PrintStream out, Path stage, LogSink sink) throws IOException {
        List<Path> targets = opts.files();
        if (targets.isEmpty()) {
            throw new UsageError("audit 需要一个目录或文件");
        }
        Audit audit = new Audit(stage, opts.bool("verbose"), out, sink);
        int errors = audit.run(targets, opts.packs());
        return errors == 0 ? EX_OK : EX_FAILED;
    }

    private static int pair(Opts opts, PrintStream out, Path stage, LogSink sink) throws IOException {
        List<Path> files = opts.files();
        if (files.size() < 2) {
            throw new UsageError("pair 需要 <模型文件> <动画文件> 两个参数");
        }
        Report rep = new Report("pair", out);
        HeadlessEnv env = envFor(files, opts.packs(), stage);
        try {
            Pair pair = new Pair(env, stage);
            pair.run(files.get(0), files.get(1), opts.pack(), opts.string("clip"), opts.string("bone"),
                    opts.string("at"), opts.bool("keys"), opts.bool("table"), rep);
            AnimSampler.check(pair.motions(), rep);
            sink.drainLibraryLines(rep);
            rep.finish();
        } finally {
            env.close();
        }
        return rep.errors() == 0 ? EX_OK : EX_FAILED;
    }

    private static int selftest(Opts opts, PrintStream out, Path work, LogSink sink) throws IOException {
        SelfTest test = new SelfTest(out);
        int failed = test.run(work.resolve("selftest"));
        sink.drainLibraryLines(new Report("selftest_log", out));
        return failed == 0 ? EX_OK : EX_FAILED;
    }

    /**
     * 常驻的 MCP stdio 服务。
     *
     * <p>它不做任何校核逻辑，只是把同一批 {@link Inspector}/{@link Pair}/{@link Audit} 套上 JSON 外壳，
     * 所以 {@code tools/out/last-*.log} 与外部 AI 拿到的结论永远同源。工具自己会按需建
     * {@link HeadlessEnv}，因此这里只交暂存目录与日志抓取器。
     */
    private static int mcp(Path work, Path stage, LogSink sink) {
        // System.out 已在 dispatch 里被指到 stderr；这里不再动它，免得把「谁先绑定 stdout」
        // 这条时序线索搅浑。
        PrintStream diagnostics = McpServer.diagnostics(work);
        return McpServer.serve(diagnostics, new McpTools(work, stage, sink, diagnostics));
    }

    /** 环境自检的事实行；{@code dispatch} 与 MCP 的 {@code capabilities} 共用，免得出两套口径。 */
    static boolean environment(Report boot) {
        return checkClasspath(boot);
    }

    // ------------------------------------------------------------------
    // 环境与参数
    // ------------------------------------------------------------------

    /** pack root = 各文件向上找到的 {@code assets} 父目录 + {@code --pack} + 暂存目录。 */
    static HeadlessEnv envFor(List<Path> files, List<Path> packs, Path stage) throws IOException {
        LinkedHashSet<Path> roots = new LinkedHashSet<>();
        for (Path file : files) {
            if (!Files.isRegularFile(file)) {
                throw new IOException("文件不存在: " + file);
            }
            Path parent = HeadlessEnv.findAssetsParent(file);
            if (parent != null) {
                roots.add(parent.toAbsolutePath().normalize());
            }
        }
        for (Path pack : packs) {
            if (!Files.isDirectory(pack)) {
                throw new IOException("资源包根不存在: " + pack);
            }
            roots.add(pack.toAbsolutePath().normalize());
        }
        roots.add(stage.toAbsolutePath().normalize());
        return HeadlessEnv.over(new ArrayList<>(roots));
    }

    /**
     * 参数来源的最小抽象：CLI 开关与 MCP 的 JSON 都能套进来，于是「工具到底用什么选项解析」
     * 永远只有一条路径。{@code bool} 默认实现允许显式 {@code false}，是为了让 JSON 调用方能写
     * {@code "mirror": false}；CLI 的裸开关存的是 {@code "true"}，行为不变。
     */
    interface Flags {
        boolean has(String name);

        @Nullable
        String string(String name);

        default boolean bool(String name) {
            return has(name) && !"false".equalsIgnoreCase(string(name));
        }
    }

    /**
     * 只有给了任一几何开关时才构造显式选项，否则交回 {@code null} 让解析器用自己的默认值
     * ——「工具自己决定了一套参数」是最坏的取证结果，因为它绕开了游戏真实走的那条路。
     */
    @Nullable
    static ObjParseOptions buildOptions(Flags opts) {
        boolean touched = opts.has("scale") || opts.has("no-mirror") || opts.has("mirror")
                || opts.has("flip-v") || opts.has("no-flip-v") || opts.has("double-sided")
                || opts.has("dedup") || opts.has("preset");
        if (!touched) {
            return null;
        }
        ObjParseOptions base = "obj".equals(opts.string("preset"))
                ? ObjParseOptions.DEFAULT
                : ObjParseOptions.presetBlockbench();
        ObjParseOptions.Builder builder = base.toBuilder();
        if (opts.has("scale")) {
            builder.scale(Float.parseFloat(opts.string("scale")));
        }
        if (opts.bool("no-mirror")) {
            builder.convertToMinecraftSpace(false);
        }
        if (opts.bool("mirror")) {
            builder.convertToMinecraftSpace(true);
        }
        if (opts.bool("flip-v")) {
            builder.flipUvV(true);
        }
        if (opts.bool("no-flip-v")) {
            builder.flipUvV(false);
        }
        if (opts.bool("double-sided")) {
            builder.doubleSided(true);
        }
        if (opts.has("dedup")) {
            builder.deduplicate(!"off".equals(opts.string("dedup")));
        }
        return builder.build();
    }

    /**
     * 缺了 MC 或库的类时，把该跑的那条 gradle 任务直接说出来，别让人去翻构建脚本。
     *
     * <p>这里不涉「哪个 jar 提供类」的推测：只报缺不缺，具体 classpath 怎么拼是
     * {@code objtools.ps1} 的责任，两边各管一段才能定位问题。
     */
    private static boolean checkClasspath(Report boot) {
        boolean ok = true;
        ok &= report(boot, "mc_resource_manager", "net.minecraft.server.packs.resources.MultiPackResourceManager");
        ok &= report(boot, "mc_path_pack", "net.minecraft.server.packs.PathPackResources");
        ok &= report(boot, "objmeshlib_context", "net.objmeshlib.api.load.IModelContext");
        ok &= report(boot, "objmeshlib_parsers", "net.objmeshlib.internal.load.BuiltinModelParsers");
        ok &= report(boot, "objmeshlib_anim", "net.objmeshlib.internal.anim.AnimationFormat");
        reportLibrary(boot);
        ok &= report(boot, "gson", "com.google.gson.JsonParser");
        ok &= report(boot, "joml", "org.joml.Matrix4f");
        // log4j-core 可选：抓不上只会少一半证据，不该阻止工具跑
        report(boot, "log4j_core", "org.apache.logging.log4j.core.LoggerContext");
        reportFml(boot);
        if (!ok) {
            boot.error("classpath_incomplete 先跑 build/classes/java/main 与 build/moddev/artifacts 的构建"
                    + "（脚本会提示哪一项缺）");
        }
        return ok;
    }

    /**
     * patched MC 在 {@code ResourceLocation} 的静态初始化里就会读 {@code FMLEnvironment.production}，
     * 所以这个工具一个 mod 都不加载也绕不开 FML。本机依赖缓存里只有 FML 的 sources jar，二进制缺失时
     * 由 {@code tools/src/net/neoforged/fml/loading/FMLEnvironment.java} 顶上。
     *
     * <p>这里只报告类从哪来、不参与成败判定：如果哪天 gradle 把真的 {@code loader-*.jar} 拉回来了，
     * 它会排在 classpath 前面赢过 shim，来源行是唯一能看出「现在用的是哪个」的地方。
     */
    private static void reportFml(Report boot) {
        try {
            Class<?> type = Class.forName("net.neoforged.fml.loading.FMLEnvironment");
            java.security.CodeSource source = type.getProtectionDomain().getCodeSource();
            String from = source == null || source.getLocation() == null ? "unknown"
                    : source.getLocation().toString().replace('\\', '/');
            Object production = type.getField("production").get(null);
            boot.line("fml_environment", (from.contains("tools/out/classes") ? "shim" : "jar")
                    + " production=" + production);
            boot.raw("  fml_from=" + from);
        } catch (Throwable missing) {
            boot.line("fml_environment", "missing: " + missing.getClass().getName());
        }
    }

    /**
     * 报告真正被 JVM 选中的那一份库代码在哪。
     *
     * <p>classpath 先排 {@code clientLegacyClasspath.txt} 的 97 条，再排 {@code build/classes/java/main}；
     * 只要前头任何一个 jar 里也装了 {@code net.objmeshlib}（比如上一版 mod jar 被依赖列进来了），
     * 它就会盖掉当前源码编出的类，工具验的就不再是仓库里的代码。这行是唯一能看出这件事的地方。
     */
    private static void reportLibrary(Report boot) {
        for (String className : new String[] {"net.objmeshlib.api.anim.SkeletonPose",
                "net.objmeshlib.api.math.ObjMath", "net.objmeshlib.internal.bb.GeoJsonParser"}) {
            String simple = className.substring(className.lastIndexOf('.') + 1);
            String key = "lib_" + simple.replaceAll("(?<!^)(?=[A-Z])", "_").toLowerCase(java.util.Locale.ROOT);
            boot.line(key, codeSourceOf(className));
        }
    }

    private static String codeSourceOf(String className) {
        try {
            // 不初始化类：只看它从哪个路径加载，免得探针本身把静态块跑一遍
            Class<?> type = Class.forName(className, false, ToolsMain.class.getClassLoader());
            java.security.CodeSource source = type.getProtectionDomain().getCodeSource();
            String from = source == null || source.getLocation() == null ? "unknown"
                    : source.getLocation().toString().replace('\\', '/');
            return type.getSimpleName() + "<-" + from;
        } catch (Throwable missing) {
            return className + "<-unresolved:" + missing.getClass().getSimpleName();
        }
    }

    private static boolean report(Report boot, String key, String className) {
        String state = probe(className);
        boot.line(key, state);
        return state.equals("ok");
    }

    private static String probe(String className) {
        try {
            Class.forName(className);
            return "ok";
        } catch (Throwable missing) {
            return "missing";
        }
    }

    private static Path workDir() {
        String override = System.getProperty("objtools.work");
        return override == null ? Paths.get("tools", "out") : Paths.get(override);
    }

    private static void usage(PrintStream out) {
        out.println("[usage] objtools.ps1 parse <file...> [--pack <dir>] [--anim] [--model <geo.json>] "
                + "[--preset bb|obj] [--scale F] [--mirror|--no-mirror] [--flip-v|--no-flip-v] "
                + "[--double-sided] [--dedup off] [--verbose]");
        out.println("[usage] objtools.ps1 audit <dir|file...> [--pack <dir>] [--verbose]");
        out.println("[usage] objtools.ps1 pair <model> <animation> [--bone N] [--clip N] [--at 0,0.5,1] "
                + "[--keys] [--table]");
        out.println("[usage] objtools.ps1 selftest");
        out.println("[usage] objtools.ps1 mcp            # stdio JSON-RPC 门面，stdout 只走协议");
        out.println("[usage] exit 0=ok 1=findings 2=usage/environment");
    }

    /** 极简参数读取：位置参数与开关混着写也行，工具不该在参数顺序上挑刺。 */
    private static final class Opts implements Flags {
        private final List<Path> files = new ArrayList<>();
        private final List<Path> packs = new ArrayList<>();
        private final java.util.Map<String, String> values = new java.util.LinkedHashMap<>();
        private final String[] argv;

        Opts(String[] argv, int from) {
            this.argv = argv;
            for (int i = from; i < argv.length; i++) {
                String token = argv[i];
                if (!token.startsWith("--")) {
                    this.files.add(Paths.get(token).toAbsolutePath().normalize());
                    continue;
                }
                String name = token.substring(2);
                if (name.equals("pack")) {
                    this.packs.add(Paths.get(require(argv, ++i, name)).toAbsolutePath().normalize());
                } else if (isValueFlag(name)) {
                    this.values.put(name, require(argv, ++i, name));
                } else {
                    this.values.put(name, "true");
                }
            }
        }

        private static boolean isValueFlag(String name) {
            return switch (name) {
                case "scale", "model", "at", "bone", "clip", "preset", "dedup" -> true;
                default -> false;
            };
        }

        private static String require(String[] argv, int index, String name) {
            if (index >= argv.length) {
                throw new IllegalArgumentException("--" + name + " 缺少取值");
            }
            return argv[index];
        }

        List<Path> files() {
            return this.files;
        }

        List<Path> packs() {
            return this.packs;
        }

        @Override
        public boolean has(String name) {
            return this.values.containsKey(name);
        }

        @Override
        public boolean bool(String name) {
            return this.values.containsKey(name);
        }

        @Override
        @Nullable
        public String string(String name) {
            return this.values.get(name);
        }

        @Nullable
        Path pack() {
            return this.packs.isEmpty() ? null : this.packs.get(0);
        }

        @Nullable
        Path path(String name) {
            String value = this.values.get(name);
            return value == null ? null : Paths.get(value).toAbsolutePath().normalize();
        }
    }

    private static final class UsageError extends RuntimeException {
        UsageError(String message) {
            super(message);
        }
    }
}
