package net.objmeshlib.internal.client.preview;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

/**
 * 放置副本落盘层的离线往返校核（{@code objtools.ps1 selftest} 调用）。
 *
 * <h2>为什么单开一个包内探针类</h2>
 * {@link PlacementStore} 与它的 {@link PlacementStore.Entry} 都是包内可见，工具主包够不着；
 * 把它挪到 {@code tools/src} 下的同名包里，就能直接驱动真实代码，而不是在工具里抄一份
 * 「我以为的」读写规则——抄来的那一份永远不会红。
 *
 * <h2>这里刻意不碰的东西</h2>
 * 全类只做文件读写与坐标换算，一次 {@code Minecraft.getInstance()} 都没有，
 * 所以无头进程跑得动。渲染、锚点跟随、动画快照属于 {@code ModelPreview}，只能回游戏里取证。
 */
public final class PlacementStoreChecks {
    /** 一条断言的结果；名字/细节由 {@code SelfTest} 统一打印，保持与其余用例同一口径。 */
    public record Finding(String name, boolean pass, String detail) {
    }

    private static final List<Finding> FINDINGS = new ArrayList<>();

    private PlacementStoreChecks() {
    }

    /** 独立入口：{@code SelfTest} 那条接线还没通时（或想单独复验落盘层时）用它。 */
    public static void main(String[] args) {
        PrintStream out = System.out;
        int failed = 0;
        for (Finding finding : run(Paths.get(args.length == 0 ? "tools/out/placement-check" : args[0]))) {
            out.println("[place] case=" + finding.name() + " pass=" + finding.pass() + " " + finding.detail());
            if (!finding.pass()) {
                failed++;
            }
        }
        out.println("[place] failed=" + failed + " result=" + (failed == 0 ? "ok" : "failed"));
        System.exit(failed == 0 ? 0 : 1);
    }

    /** @return 本次跑出的全部断言结果（不抛异常：单条用例坏了也要继续跑完剩下的） */
    public static List<Finding> run(Path work) {
        FINDINGS.clear();
        try {
            // 每轮从零开始：上一轮的 .removed-* 与副本会让「条目数」这类断言变成历史残留的函数
            wipe(work);
            Files.createDirectories(work);
            snapKeepsBlockCenters();
            roundTrip(work.resolve("free-block"), true);
            roundTrip(work.resolve("free-block2"), false);
            legacyRecordWithoutMode(work.resolve("legacy"));
            modeFieldTamperedFallsBack();
            removalKeepsBackup(work.resolve("remove"));
            scopesAreDimensionKeyed(work.resolve("scope"));
            rejectsPathEscape(work.resolve("escape"));
            copiesDependencies(work.resolve("deps"));
            cleansStagingOnFailure(work.resolve("staging"));
            rejectsOutOfRange(work.resolve("range"));
            resourceBackedEntry(work.resolve("resource"));
            groupRoundTrip(work.resolve("group"));
            groupNameSanitized();
            retagKeepsOtherFields(work.resolve("retag"));
            shiftFollowsMode(work.resolve("shift"));
        } catch (IOException | RuntimeException e) {
            // 环境层面的失败也要变成一条 finding，否则整批用例静默消失看起来像「全过」
            add("placement_probe_aborted", false, "threw=" + e.getClass().getName() + " msg=" + e.getMessage());
        }
        return List.copyOf(FINDINGS);
    }

    // ------------------------------------------------------------------
    // 用例
    // ------------------------------------------------------------------

    private static void wipe(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            for (Path part : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(part);
            }
        }
    }

    /** 吸附只改水平格心与竖直下底面，不引入浮点残差——否则重启几次就飘出格了。 */
    private static void snapKeepsBlockCenters() {
        Vec3 a = PlacementStore.snap(new Vec3(12.37, 5.42, -4.8));
        add("snap_positive", nearly(a, 12.5, 5.0, -4.5), vec(a));
        Vec3 b = PlacementStore.snap(new Vec3(-0.5, -1.2, 3.9));
        add("snap_negative", nearly(b, -0.5, -2.0, 3.5), vec(b));
        // 已经贴好格心的再吸一次必须原地不动（命令里连按两次 place 就是这个路径）
        Vec3 c = PlacementStore.snap(a);
        add("snap_idempotent", nearly(c, a.x, a.y, a.z), vec(c));
    }

    /** 两种模式各存一份，重开一个 store 读回来：位置与模式都得原样。 */
    private static void roundTrip(Path root, boolean block) throws IOException {
        String tag = block ? "block" : "free";
        Files.createDirectories(root);
        Path model = writeModel(root.resolve("src-" + tag), "m.obj");
        PlacementStore store = new PlacementStore(root, "minecraft:overworld");
        Vec3 raw = new Vec3(block ? 12.37 : 12.345678, block ? 5.42 : 2.5, block ? -4.8 : -3.75);
        Vec3 want = block ? PlacementStore.snap(raw) : raw;
        JsonObject settings = new JsonObject();
        settings.addProperty("placeMode", tag);
        settings.addProperty("scale", 0.25F);
        PlacementStore.Entry entry = store.add(want, settings, model, null, List.of());
        add("place_" + tag + "_id", entry.id().matches("[a-f0-9]{12}"), "id=" + entry.id());

        // 换个实例读，等价于退世界再进：内存里的东西一概不继承
        List<PlacementStore.Entry> again = new PlacementStore(root, "minecraft:overworld").read();
        PlacementStore.Entry back = find(again, entry.id());
        add("place_" + tag + "_reload", back != null, "entries=" + again.size());
        if (back == null) {
            return;
        }
        add("place_" + tag + "_mode", tag.equals(back.mode()), "mode=" + back.mode());
        add("place_" + tag + "_position", nearly(back.position(), want.x, want.y, want.z), vec(back.position()));
        add("place_" + tag + "_settings", Math.abs(back.settings().get("scale").getAsDouble() - 0.25) < 1.0E-9,
                "settings=" + back.settings());
        add("place_" + tag + "_model_copied", back.model() != null && Files.isRegularFile(back.model())
                && back.model().startsWith(dir(root, "minecraft:overworld").resolve(entry.id())),
                "model=" + back.model());
        if (block) {
            // 方块模式的持久化承诺：重启后仍落在格心上，不会因浮点累加偏离
            Vec3 p = back.position();
            add("place_block_stays_on_grid", nearly(mod1(p.x), 0.5) && nearly(mod1(p.y), 0.0)
                    && nearly(mod1(p.z), 0.5), vec(p));
        }
    }

    /** 旧记录没 group 键：当散件处理，不能报坏。 */
    private static void legacyRecordWithoutMode(Path root) throws IOException {
        Files.createDirectories(root);
        PlacementStore store = new PlacementStore(root, "minecraft:overworld");
        Path folder = dir(root, "minecraft:overworld").resolve("0123456789ab");
        Path assets = Files.createDirectories(folder.resolve("assets/placed"));
        Files.writeString(assets.resolve("old.obj"), "# legacy\n", StandardCharsets.UTF_8);
        JsonObject settings = new JsonObject();
        settings.addProperty("align", "ground");
        JsonObject o = new JsonObject();
        o.addProperty("x", 1.5);
        o.addProperty("y", 4.0);
        o.addProperty("z", -2.5);
        o.addProperty("file", "assets/placed/old.obj");
        o.add("settings", settings);
        PlacementStore.writeJson(folder.resolve("placement.json"), o);

        List<PlacementStore.Entry> entries = store.read();
        PlacementStore.Entry back = find(entries, "0123456789ab");
        add("place_legacy_read", back != null, "entries=" + entries.size());
        if (back == null) {
            return;
        }
        add("place_legacy_mode_free", PlacementStore.MODE_FREE.equals(back.mode()), "mode=" + back.mode());
        add("place_legacy_group_empty", back.group().isEmpty(), "group=" + back.group());
        add("place_legacy_keeps_settings", "ground".equals(back.settings().get("align").getAsString()),
                "settings=" + back.settings());
    }

    /** 手改坏 placeMode（数字、对象、缺键）只回落 free，不能把整条记录拖崩。 */
    private static void modeFieldTamperedFallsBack() {
        JsonObject number = new JsonObject();
        number.addProperty("placeMode", 7);
        JsonObject nested = new JsonObject();
        nested.add("placeMode", new JsonObject());
        JsonObject upper = new JsonObject();
        upper.addProperty("placeMode", "BLOCK");
        add("mode_number_free", PlacementStore.MODE_FREE.equals(PlacementStore.modeOf(number)), "mode=" + PlacementStore.modeOf(number));
        add("mode_object_free", PlacementStore.MODE_FREE.equals(PlacementStore.modeOf(nested)), "mode=" + PlacementStore.modeOf(nested));
        add("mode_absent_free", PlacementStore.MODE_FREE.equals(PlacementStore.modeOf(new JsonObject())), "absent");
        add("mode_case_tolerant", PlacementStore.MODE_BLOCK.equals(PlacementStore.modeOf(upper)), "mode=" + PlacementStore.modeOf(upper));
    }

    /** 移除是改名保留：目录还在，但不再被读进活动列表。 */
    private static void removalKeepsBackup(Path root) throws IOException {
        Files.createDirectories(root);
        Path model = writeModel(root.resolve("src-remove"), "m.obj");
        PlacementStore store = new PlacementStore(root, "minecraft:overworld");
        JsonObject settings = new JsonObject();
        settings.addProperty("placeMode", PlacementStore.MODE_BLOCK);
        PlacementStore.Entry entry = store.add(PlacementStore.snap(new Vec3(3.2, 7.9, -1.4)), settings, model, null, List.of());
        store.remove(entry);
        List<PlacementStore.Entry> left = store.read();
        add("place_removed_gone", find(left, entry.id()) == null, "entries=" + left.size());
        Path backup = dir(root, "minecraft:overworld").resolve(".removed-" + entry.id());
        add("place_removed_kept", Files.isDirectory(backup), "backup=" + backup);
    }

    /** 维度不同 ⇒ 副本目录不同；同一维度两次算出的键必须一致。 */
    private static void scopesAreDimensionKeyed(Path root) throws IOException {
        Files.createDirectories(root);
        Path model = writeModel(root.resolve("src-scope"), "m.obj");
        PlacementStore over = new PlacementStore(root, "minecraft:overworld");
        PlacementStore nether = new PlacementStore(root, "minecraft:the_nether");
        add("scope_key_stable", over.scope().equals(new PlacementStore(root, "minecraft:overworld").scope()),
                "scope=" + over.scope());
        add("scope_key_differs", !over.scope().equals(nether.scope()), "nether=" + nether.scope());
        JsonObject settings = new JsonObject();
        over.add(new Vec3(1.0, 2.0, 3.0), settings, model, null, List.of());
        add("scope_overworld_only", nether.read().isEmpty() && over.read().size() == 1,
                "nether=" + nether.read().size() + " over=" + over.read().size());
    }

    /** 存档里的记录不可信：绝对路径与 {@code ..} 逃逸都必须在读入时被丢掉。 */
    private static void rejectsPathEscape(Path root) throws IOException {
        Files.createDirectories(root);
        Path outside = Files.createDirectories(root.resolve("outside"));
        Files.writeString(outside.resolve("evil.obj"), "# outside\n", StandardCharsets.UTF_8);
        PlacementStore store = new PlacementStore(root, "minecraft:overworld");
        writeRawEntry(dir(root, "minecraft:overworld"), "aaaaaaaaaaaa", "../../outside/evil.obj");
        writeRawEntry(dir(root, "minecraft:overworld"), "bbbbbbbbbbbb", outside.resolve("evil.obj").toString());
        writeRawEntry(dir(root, "minecraft:overworld"), "cccccccccccc", "assets/placed/absent.obj");
        add("escape_rejected", store.read().isEmpty(), "entries=" + store.read().size());
    }

    /** 同目录的 .mtl / 贴图要一起进副本目录，否则重进世界只剩白模。 */
    private static void copiesDependencies(Path root) throws IOException {
        Files.createDirectories(root);
        Path base = root.resolve("src-deps");
        Path model = writeModel(base, "m.obj");
        Files.writeString(base.resolve("m.mtl"), "newmtl a\n", StandardCharsets.UTF_8);
        Files.createDirectories(base.resolve("textures"));
        Files.writeString(base.resolve("textures/t.png"), "png", StandardCharsets.UTF_8);
        PlacementStore store = new PlacementStore(root, "minecraft:overworld");
        PlacementStore.Entry entry = store.add(new Vec3(0.5, 64.0, 0.5), new JsonObject(), model, null,
                List.of(base.resolve("m.mtl").toRealPath(), base.resolve("textures/t.png").toRealPath()));
        PlacementStore.Entry back = find(store.read(), entry.id());
        Path instance = dir(root, "minecraft:overworld").resolve(entry.id());
        Path folder = back == null || back.model() == null ? null : back.model().getParent();
        add("deps_mtl_follows", folder != null && Files.isRegularFile(folder.resolve("m.mtl")), "folder=" + folder);
        add("deps_texture_follows", folder != null && Files.isRegularFile(folder.resolve("textures/t.png")),
                "folder=" + folder);
        // 记录里只能有实例内的相对路径：写进本机绝对路径的话，换台机器 / 换存档就全废了
        add("deps_no_absolute_path", Files.isRegularFile(instance.resolve("placement.json"))
                && !rawJson(instance).contains("src-deps"), "json=" + rawJson(instance));
    }

    /** 校验没过时自己建的暂存目录必须清掉，不然存档里会攒一堆 {@code .placing-*}。 */
    private static void cleansStagingOnFailure(Path root) throws IOException {
        Files.createDirectories(root);
        PlacementStore store = new PlacementStore(root, "minecraft:overworld");
        Path model = writeModel(root.resolve("src-clean"), "m.obj");
        Path stray = writeModel(root.resolve("elsewhere"), "dep.png");
        boolean threw = false;
        try {
            store.add(new Vec3(0.5, 0.5, 0.5), new JsonObject(), model, null, List.of(stray));
        } catch (IOException expected) {
            threw = true;
        }
        add("staging_failure_throws", threw, "threw=" + threw);
        Path dimension = dir(root, "minecraft:overworld");
        List<String> leftovers = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dimension)) {
            stream.filter(p -> {
                String n = p.getFileName().toString();
                return n.startsWith(".placing-") || n.startsWith(".objmeshlib-");
            }).forEach(p -> leftovers.add(p.getFileName().toString()));
        }
        add("staging_cleaned", leftovers.isEmpty(), "left=" + leftovers);
    }

    private static void rejectsOutOfRange(Path root) throws IOException {
        Files.createDirectories(root);
        Path model = writeModel(root.resolve("src-range"), "m.obj");
        PlacementStore store = new PlacementStore(root, "minecraft:overworld");
        boolean threw = false;
        try {
            store.add(new Vec3(4.0E7, 0.0, 0.0), new JsonObject(), model, null, List.of());
        } catch (IOException expected) {
            threw = true;
        }
        add("far_position_rejected", threw, "threw=" + threw);
    }

    /** 多方块结构的核心：一批副本共用一个组名，换个 store 读回来仍在同一组。 */
    private static void groupRoundTrip(Path root) throws IOException {
        Files.createDirectories(root);
        Path model = writeModel(root.resolve("src-group"), "m.obj");
        PlacementStore store = new PlacementStore(root, "minecraft:overworld");
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            JsonObject settings = new JsonObject();
            settings.addProperty("placeMode", PlacementStore.MODE_BLOCK);
            settings.addProperty("group", "大门 2号");
            ids.add(store.add(PlacementStore.snap(new Vec3(10.2 + i, 64.0, 3.7)), settings, model, null, List.of()).id());
        }
        JsonObject loose = new JsonObject();
        loose.addProperty("placeMode", PlacementStore.MODE_FREE);
        String looseId = store.add(new Vec3(11.5, 64.0, 3.5), loose, model, null, List.of()).id();

        List<PlacementStore.Entry> again = new PlacementStore(root, "minecraft:overworld").read();
        add("group_size", again.size() == 4, "entries=" + again.size());
        int hit = 0;
        for (PlacementStore.Entry entry : again) {
            if (ids.contains(entry.id())) {
                hit += "大门 2号".equals(entry.group()) ? 1 : 0;
            }
        }
        add("group_survives_reload", hit == 3, "hit=" + hit);
        add("group_loose_stays_empty", containsGroup(again, looseId, ""), "loose=" + looseId);
        // 存盘的只是标签，组名不进目录名：所有副本依旧平铺在同一维度目录下
        long folders;
        try (var stream = Files.list(dir(root, "minecraft:overworld"))) {
            folders = stream.filter(p -> p.getFileName().toString().matches("[a-f0-9]{12}")).count();
        }
        add("group_is_only_a_label", folders == 4, "folders=" + folders);
    }

    /** 组名是玩家手打的：太长、带控制字符、大小写不一致都不能把记录弄坏。 */
    private static void groupNameSanitized() {
        JsonObject longName = new JsonObject();
        longName.addProperty("group", "名".repeat(80));
        add("group_capped", PlacementStore.groupOf(longName).length() == 48,
                "len=" + PlacementStore.groupOf(longName).length());
        JsonObject ctrl = new JsonObject();
        ctrl.addProperty("group", "  a\u0000b\u0007c  ");
        add("group_control_stripped", "abc".equals(PlacementStore.groupOf(ctrl)),
                "group=" + PlacementStore.groupOf(ctrl));
        // 数字这种标量跟 modeOf 一样按字符串收下（手改 JSON 留下 "123" 组名比默默丢组更好查）
        JsonObject number = new JsonObject();
        number.addProperty("group", 123);
        add("group_number_coerced", "123".equals(PlacementStore.groupOf(number)),
                "group=" + PlacementStore.groupOf(number));
        // 对象/数组是真正读不出来的形状，只能当散件，不能抛异常把整份存档带崩
        JsonObject broken = new JsonObject();
        broken.add("group", new JsonObject());
        add("group_struct_dropped", PlacementStore.groupOf(broken).isEmpty(), "group=" + PlacementStore.groupOf(broken));
        add("group_case_insensitive", PlacementStore.sameGroup("Gate A", "gate a"), "Gate A vs gate a");
        add("group_empty_not_match", !PlacementStore.sameGroup("", "x"), "empty vs x");
    }

    /** 改组名只能动 group：坐标、模式、贴图设置都得原样留着。 */
    private static void retagKeepsOtherFields(Path root) throws IOException {
        Files.createDirectories(root);
        Path model = writeModel(root.resolve("src-retag"), "m.obj");
        PlacementStore store = new PlacementStore(root, "minecraft:overworld");
        JsonObject settings = new JsonObject();
        settings.addProperty("placeMode", PlacementStore.MODE_FREE);
        settings.addProperty("align", "ground");
        PlacementStore.Entry entry = store.add(new Vec3(1.5, 2.5, 3.5), settings, model, null, List.of());
        PlacementStore.Entry retagged = store.retag(entry, "塔身");
        PlacementStore.Entry read = find(store.read(), entry.id());
        add("retag_applied", "塔身".equals(read.group()), "group=" + read.group());
        add("retag_keeps_position", nearly(read.position(), 1.5, 2.5, 3.5), vec(read.position()));
        add("retag_keeps_mode", PlacementStore.MODE_FREE.equals(read.mode()), "mode=" + read.mode());
        add("retag_keeps_settings", "ground".equals(read.settings().get("align").getAsString())
                && read.model() != null, "settings=" + read.settings());
        PlacementStore.Entry cleared = store.retag(read, "");
        add("retag_clear_back", cleared.group().isEmpty(), "group=" + cleared.group());
    }

    /** 整组平移：block 副本平移后重新贴格心，free 副本原样走，其余字段不变。 */
    private static void shiftFollowsMode(Path root) throws IOException {
        Files.createDirectories(root);
        Path model = writeModel(root.resolve("src-shift"), "m.obj");
        PlacementStore store = new PlacementStore(root, "minecraft:overworld");
        JsonObject block = new JsonObject();
        block.addProperty("placeMode", PlacementStore.MODE_BLOCK);
        block.addProperty("group", "墙");
        PlacementStore.Entry onGrid = store.add(new Vec3(20.5, 70.0, -3.5), block, model, null, List.of());
        // x、z 落在格心（floor+0.5），y 落在格底（floor），步进过半格就要换格
        PlacementStore.Entry movedBlock = store.shift(onGrid, new Vec3(20.5 + 0.7, 70.0 + 1.3, -3.5 - 0.6));
        add("shift_block_resnaps", nearly(movedBlock.position(), 21.5, 71.0, -4.5), vec(movedBlock.position()));
        // 不足半格的微调吸回原格，不会把整组结构越推越偏
        PlacementStore.Entry nudged = store.shift(movedBlock, new Vec3(21.5 + 0.2, 71.0 + 0.3, -4.5 + 0.4));
        add("shift_block_nudge_snaps_back", nearly(nudged.position(), 21.5, 71.0, -4.5), vec(nudged.position()));
        add("shift_block_keeps_group", "墙".equals(movedBlock.group())
                && PlacementStore.MODE_BLOCK.equals(movedBlock.mode()), "g=" + movedBlock.group() + " m=" + movedBlock.mode());
        JsonObject free = new JsonObject();
        free.addProperty("placeMode", PlacementStore.MODE_FREE);
        PlacementStore.Entry offGrid = store.add(new Vec3(5.25, 12.0, 6.75), free, model, null, List.of());
        PlacementStore.Entry movedFree = store.shift(offGrid, new Vec3(5.25 + 0.1, 12.0, 6.75 - 0.05));
        add("shift_free_verbatim", nearly(movedFree.position(), 5.35, 12.0, 6.7), vec(movedFree.position()));
        add("shift_keeps_model", movedFree.model() != null && Files.isRegularFile(movedFree.model())
                && movedFree.name().equals(offGrid.name()), "name=" + movedFree.name());
        // 越界平移宁可在命令里报错，也不写一条 read() 会默默跳过的记录
        boolean threw = false;
        try {
            store.shift(movedFree, new Vec3(9.0E7, 0.0, 0.0));
        } catch (IOException expected) {
            threw = true;
        }
        add("shift_far_rejected", threw, "threw=" + threw);
        add("shift_far_leaves_record", find(store.read(), movedFree.id()) != null, "id=" + movedFree.id());
    }

    private static boolean containsGroup(List<PlacementStore.Entry> entries, String id, String group) {
        PlacementStore.Entry hit = find(entries, id);
        return hit != null && group.equals(hit.group());
    }

    /** 资源包通路的副本只存 id，不往存档里拷文件。 */
    private static void resourceBackedEntry(Path root) throws IOException {
        Files.createDirectories(root);
        PlacementStore store = new PlacementStore(root, "minecraft:overworld");
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("objmeshlib", "models/entity/box.obj");
        PlacementStore.Entry entry = store.add(new Vec3(2.5, 3.0, 4.5), new JsonObject(), null, id, List.of());
        PlacementStore.Entry back = find(store.read(), entry.id());
        add("resource_roundtrip", back != null && id.equals(back.resource()) && back.model() == null,
                "resource=" + (back == null ? "none" : back.resource()) + " model=" + (back == null ? "none" : back.model()));
    }

    // ------------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------------

    private static Path dir(Path root, String dimension) {
        return root.resolve("data/objmeshlib").resolve(PlacementStore.key(dimension));
    }

    private static Path writeModel(Path base, String name) throws IOException {
        Files.createDirectories(base);
        Path file = base.resolve(name);
        Files.writeString(file, """
                o cube
                v 0 0 0
                v 1 0 0
                v 0 1 0
                f 1 2 3
                """, StandardCharsets.UTF_8);
        return file;
    }

    /** 直接手写一条记录，用来构造 {@code add()} 绝不会产出的坏输入。 */
    private static void writeRawEntry(Path dimensionDir, String id, String file) throws IOException {
        Path folder = Files.createDirectories(dimensionDir.resolve(id));
        JsonObject o = new JsonObject();
        o.addProperty("x", 0.5);
        o.addProperty("y", 0.5);
        o.addProperty("z", 0.5);
        o.addProperty("file", file);
        o.add("settings", new JsonObject());
        PlacementStore.writeJson(folder.resolve("placement.json"), o);
    }

    private static String rawJson(Path instance) throws IOException {
        if (instance == null || !Files.isRegularFile(instance.resolve("placement.json"))) {
            return "none";
        }
        return Files.readString(instance.resolve("placement.json"), StandardCharsets.UTF_8);
    }

    private static PlacementStore.Entry find(List<PlacementStore.Entry> entries, String id) {
        for (PlacementStore.Entry entry : entries) {
            if (entry.id().equals(id)) {
                return entry;
            }
        }
        return null;
    }

    /** 存进 JSON 的是 double，读回来允许 1e-6 的表示误差；方块格判定用不到更高精度。 */
    private static boolean nearly(double a, double b) {
        return Math.abs(a - b) <= 1.0E-6;
    }

    private static boolean nearly(Vec3 a, double x, double y, double z) {
        return nearly(a.x, x) && nearly(a.y, y) && nearly(a.z, z);
    }

    private static double mod1(double v) {
        return v - Math.floor(v);
    }

    private static String vec(Vec3 v) {
        return String.format(java.util.Locale.ROOT, "%.4f %.4f %.4f", v.x, v.y, v.z);
    }

    private static void add(String name, boolean pass, String detail) {
        FINDINGS.add(new Finding(name, pass, detail));
    }
}
