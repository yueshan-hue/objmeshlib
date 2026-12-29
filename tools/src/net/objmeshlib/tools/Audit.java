package net.objmeshlib.tools;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jetbrains.annotations.Nullable;

/**
 * 目录批扫：把一个示例 mod 的全部资源过一遍真实解析链，再按规则汇总。
 *
 * <h2>为什么默认不碰动画文件</h2>
 * 动画必须配对几何才有意义，而「按名字猜配对」正是本库明确不做的行为
 * （见 {@code docs/ROADMAP.md} 的「不猜资源」）。批扫阶段只把动画计入 {@code skipped_animation}
 * 并提示改用 {@code pair}，宁可少说一半，也不给出没有依据的结论。
 *
 * <h2>哪些 {@code .json} 会被直接跳过</h2>
 * 判据只用内容嗅探，不看文件名，也不用位置猜意图：嗅出 {@code geometry}/{@code animation}/
 * {@code java_model} 的都在本库职责内，照旧送进解析链——带 {@code elements} 的
 * {@code models/*.json} 是并列支持的格式，按目录跳过它等于把真模型一起藏了。只有落在
 * {@code assets} 布局里、内容又什么都不像的 {@code .json}（原版 {@code parent} 引用、
 * {@code lang/}、随手放的配置）才计入 {@code vanilla_json_skipped}；把它们送进
 * {@code VanillaJsonFormatParser} 只会堆满 {@code parse_failed}，报告长到没人会看。
 * 而「内容像动画/几何、名字却是 {@code .json}」这种误放文件必须继续报，因为那正是会静默
 * 降级的那类坑（见 {@link Kinds#sniff}）。
 *
 * <h2>遍历剪枝</h2>
 * {@code build/}、{@code run/} 里同样躺着 {@code assets} 的副本，还有存档、{@code usercache}、
 * 构建报告一类的 {@code .json}。它们既不是源码也不是资源，整目录跳过并计入
 * {@code artifact_dirs_skipped}；直接点名某个目录时不剪，否则想验 {@code run/resourcepacks}
 * 的人会被自己的工具挡住。
 *
 * <h2>汇总口径</h2>
 * {@code result=failed} 只在出现 {@code err>} 时给出；纯 {@code warn>} 不影响退出码，
 * 因为作者数据里越界 UV 可能是有意的（ROADMAP 记录过 {@code verticesOutsideSheet=280} 属正常）。
 */
final class Audit {
    /** 一个文件的逐项报告；{@code name} 是相对目标目录的路径，也是 JSON 里的键。 */
    record Item(String name, Report report) {
    }

    /**
     * 一轮批扫的完整结果。MCP 的 {@code verify_pack} 只读这里，不再自己数一遍，
     * 否则「人类日志说 3 个错、JSON 说 2 个错」这种分叉根本解释不清。
     */
    record Result(Report summary, List<Item> items, int files, int models) {
    }

    private final Path stageDir;
    private final boolean verbose;
    private final PrintStream out;
    private final LogSink sink;
    private final List<Item> items = new ArrayList<>();
    private Report summary = new Report("audit", null);
    private int files;
    private int models;

    Audit(Path stageDir, boolean verbose, PrintStream out, LogSink sink) {
        this.stageDir = stageDir;
        this.verbose = verbose;
        this.out = out;
        this.sink = sink;
    }

    /** 最近一轮 {@link #run} 的结构化副本（{@code run} 之前调用只会拿到空壳）。 */
    Result result() {
        return new Result(this.summary, this.items, this.files, this.models);
    }

    /**
     * @param targets 目录或单个文件（可混合）
     * @return 累计 {@code err>} 数；调用方据此决定退出码
     */
    int run(List<Path> targets, List<Path> extraPacks) throws IOException {
        Report summary = new Report("audit", this.out);
        this.summary = summary;
        summary.line("targets", targets);
        List<Path> files = dropMirrors(collect(targets, summary), summary);
        this.files = files.size();
        this.items.clear();
        summary.line("files", files.size());
        if (files.isEmpty()) {
            summary.warn("no_files 目标里没有可解析的模型文件（后缀需为 .bbmodel/.geo.json/.obj/.json）");
            summary.finish();
            return summary.errors();
        }

        List<Path> roots = packRoots(files, extraPacks, this.stageDir);
        summary.line("pack_roots", roots.size());
        for (Path root : roots) {
            summary.raw("pack " + root);
        }

        Map<String, Integer> tally = new TreeMap<>();
        Map<String, Integer> bySuffix = new TreeMap<>();
        Map<String, Integer> byParser = new TreeMap<>();
        int models = 0;
        int animations = 0;
        int vanilla = 0;
        int parsed = 0;
        int clean = 0;
        int errors = 0;
        int warnings = 0;

        HeadlessEnv env = HeadlessEnv.over(roots);
        try {
            Inspector inspector = new Inspector(env, this.stageDir, this.verbose, this.sink);
            for (Path file : files) {
                String name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                String id = Kinds.suffixOf(name);
                bySuffix.merge(id, 1, Integer::sum);
                if (Kinds.isAnimationPath(name)) {
                    animations++;
                    continue;
                }
                if (!Kinds.modelCandidate(file)) {
                    tally.merge("skipped_suffix", 1, Integer::sum);
                    continue;
                }
                if (isVanillaJson(file, name)) {
                    vanilla++;
                    continue;
                }
                models++;
                this.models = models;
                Report item = new Report(rel(targets, file), this.out);
                this.items.add(new Item(rel(targets, file), item));
                item.attachTally(tally);
                // 一个病态文件不该让整批停住：批扫的价值在于一次跑完拿到规则分布，
                // 而不是跑到第一个意外就抱着一堆栈退出（真实语料里已经碰上一次）。
                boolean ran = false;
                String parserName = null;
                try {
                    Inspector.Outcome outcome = inspector.model(file, null, null, item);
                    ran = outcome.ran();
                    parserName = outcome.parser();
                } catch (IOException | RuntimeException e) {
                    item.error("audit_item_failed " + e.getClass().getName() + ": " + e.getMessage());
                }
                if (parserName != null) {
                    byParser.merge(parserName, 1, Integer::sum);
                }
                if (ran) {
                    parsed++;
                    if (item.errors() == 0) {
                        clean++;
                    }
                }
                errors += item.errors();
                warnings += item.warnings();
                item.finish();
            }
        } finally {
            env.close();
        }

        summary.line("models", models);
        summary.line("vanilla_json_skipped", vanilla);
        summary.line("animations_skipped", animations);
        summary.line("parsed", parsed);
        summary.line("parse_failed", models - parsed);
        summary.line("clean", clean);
        summary.line("errors", errors);
        summary.line("warnings", warnings);
        if (parsed == models && errors > 0) {
            // 不分开写就会让人误以为「格式读不动」，而实际只是贴图没跟着入库
            summary.raw("note> 全部解析通过，err> 来自资源引用（贴图缺失等），不是格式问题");
        }
        for (Map.Entry<String, Integer> entry : bySuffix.entrySet()) {
            summary.line("suffix " + entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, Integer> entry : byParser.entrySet()) {
            summary.line("parser " + entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, Integer> entry : tally.entrySet()) {
            summary.line("rule " + entry.getKey(), entry.getValue());
        }
        if (animations > 0) {
            summary.raw("note> 动画用 pair 命令核对：tools/objtools.ps1 pair <geo.json> <animation.json> --bone <名>");
        }
        if (bySuffix.containsKey(".json")) {
            summary.raw("note> .json（非 .geo.json）不参与 discover()，使用方必须逐个 register()");
        }
        summary.finish(errors + summary.errors(), warnings + summary.warnings());
        return errors + summary.errors();
    }

    /** 排序遍历，保证两次运行的输出行序一致，才能直接 diff。{@code list_assets} 复用同一条遍历规则。 */
    static List<Path> collect(List<Path> targets) throws IOException {
        return collect(targets, null);
    }

    /**
     * 同 {@link #collect(List)}，多回写一条 {@code artifact_dirs_skipped}。
     *
     * @param summary 可空；{@code list_assets} 只要文件清单，不关心计数
     */
    static List<Path> collect(List<Path> targets, @Nullable Report summary) throws IOException {
        List<Path> out = new ArrayList<>();
        List<String> pruned = new ArrayList<>();
        for (Path target : targets) {
            if (Files.isRegularFile(target)) {
                out.add(target.toAbsolutePath().normalize());
                continue;
            }
            if (!Files.isDirectory(target)) {
                throw new IOException("目标不存在: " + target);
            }
            Path root = target.toAbsolutePath().normalize();
            List<Path> found = new ArrayList<>();
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(root) && isArtifactDir(dir.getFileName().toString())) {
                        pruned.add(root.relativize(dir).toString().replace('\\', '/'));
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    // 读不动的目录/文件（占用、权限、符号环）跳过，而不是让整轮批扫崩掉
                    return FileVisitResult.SKIP_SIBLINGS;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                    if (Kinds.modelClaimable(name)) {
                        found.add(file.toAbsolutePath().normalize());
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
            found.sort(null);
            out.addAll(found);
        }
        if (summary != null && !pruned.isEmpty()) {
            summary.line("artifact_dirs_skipped", pruned.size());
            for (String rel : pruned) {
                summary.raw("pruned " + rel);
            }
            summary.raw("note> 构建/运行目录整目录跳过；要验里面的资源请把该目录直接作为目标");
        }
        return out;
    }

    /** mod 工程里必然存在、但绝不可能放源码资源的那些目录名。 */
    private static boolean isArtifactDir(String name) {
        return switch (name.toLowerCase(java.util.Locale.ROOT)) {
            case "build", "run", "runs", "run-server", "run-client", "logs", "bin", "eclipse", "idea",
                    ".gradle", ".vscode", ".idea", ".git", "node_modules" -> true;
            default -> false;
        };
    }

    /**
     * 同一个资产在 {@code src/main/resources} 与 {@code build/resources/main} 里各有一份，
     * 不去重则每条 finding 都被数两遍，{@code parse_failed} 会高一倍。只留一份，
     * 并优先留源码那份（构建产物可能是上一轮的陈旧副本，拿它验等于验错了文件）。
     */
    private static List<Path> dropMirrors(List<Path> files, Report summary) {
        LinkedHashMap<String, Path> picked = new LinkedHashMap<>();
        int mirrors = 0;
        for (Path file : orderedForDedup(files)) {
            if (picked.putIfAbsent(assetKey(file), file) == null) {
                continue;
            }
            mirrors++;
        }
        if (mirrors > 0) {
            summary.line("mirror_files_skipped", mirrors);
            summary.raw("note> 同一资产在 src 与 build 各一份时只扫源码那份（已优先 src）");
        }
        return new ArrayList<>(picked.values());
    }

    /** 源码路径排到构建产物前面；同优先级不改序（collect 已排序，行序稳定才能 diff）。 */
    private static List<Path> orderedForDedup(List<Path> files) {
        List<Path> out = new ArrayList<>(files);
        out.sort(java.util.Comparator.comparingInt(path -> dedupRank(path.toString())));
        return out;
    }

    private static int dedupRank(String path) {
        String flat = path.replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
        if (flat.contains("/src/main/resources/")) {
            return 0;
        }
        return flat.contains("/build/") ? 2 : 1;
    }

    /** {@code assets} 以下的相对路径；不在资源包布局里的文件退回绝对路径（等于不参与去重）。 */
    private static String assetKey(Path file) {
        Path root = HeadlessEnv.findAssetsParent(file);
        if (root == null) {
            return file.toString();
        }
        return root.resolve("assets").relativize(file).toString().replace('\\', '/');
    }

    /**
     * 这个 {@code .json} 是不是与本库无关的原版资产／杂项。
     *
     * <p>位置只用来回答「它在不在 {@code assets} 布局里」这一件事，剩下的判断全交给内容：
     * 嗅得出几何、动画或 {@code elements} 的都继续解析，因为那要么是本库支持的格式，要么是
     * 会被静默降级的误放文件。
     */
    private static boolean isVanillaJson(Path file, String lowerName) {
        if (!lowerName.endsWith(".json") || lowerName.endsWith(".geo.json") || Kinds.isAnimationPath(lowerName)) {
            return false;
        }
        if (HeadlessEnv.findAssetsParent(file) == null) {
            // 不在资源布局里的 .json 多是作者指名的文件，即使内容不认识也要给出判定
            return false;
        }
        return "unknown".equals(Kinds.sniff(file));
    }

    /**
     * pack root = 每个 {@code assets} 的父目录 + 显式指定的 {@code --pack} + 暂存目录。
     *
     * <p>暂存目录必须在建 env 之前就存在，否则 {@link HeadlessEnv#locate} 镜像进去的文件读不到；
     * 它即使一开始是空目录也没关系，{@code PathPackResources} 是按需解析路径的。
     */
    private static List<Path> packRoots(List<Path> files, List<Path> extraPacks, Path stageDir) throws IOException {
        LinkedHashSet<Path> roots = new LinkedHashSet<>();
        for (Path file : files) {
            @Nullable
            Path parent = HeadlessEnv.findAssetsParent(file);
            if (parent != null) {
                roots.add(parent);
            }
        }
        for (Path extra : extraPacks) {
            if (Files.isDirectory(extra)) {
                roots.add(extra.toAbsolutePath().normalize());
            }
        }
        Path stage = stageDir.toAbsolutePath().normalize();
        Files.createDirectories(stage);
        roots.add(stage);
        return new ArrayList<>(roots);
    }

    private static String rel(List<Path> targets, Path file) {
        for (Path target : targets) {
            if (!Files.isDirectory(target)) {
                continue;
            }
            Path absolute = file;
            Path root = target.toAbsolutePath().normalize();
            if (absolute.startsWith(root)) {
                return root.relativize(absolute).toString().replace('\\', '/');
            }
        }
        return file.toString();
    }
}
