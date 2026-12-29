package net.objmeshlib.tools;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import javax.imageio.ImageIO;
import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.internal.bb.BbTextureStore;
import net.objmeshlib.internal.client.preview.PlacementStoreChecks;
import net.objmeshlib.internal.obj.LooseObjLoader;
import net.objmeshlib.api.anim.AnimationClip;
import net.objmeshlib.api.anim.AnimationPlayer;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.BoneTrack;
import net.objmeshlib.api.anim.Skeleton;
import net.objmeshlib.api.math.ObjMath;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.mesh.ObjMaterial;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

/**
 * 自带回归用例：不依赖 {@code examples/} 里的作者数据，也不依赖被 {@code .gitignore} 挡掉的
 * {@code .ref/probe/}——那些探针不在版本库里，把它们当测试依据等于给工具写了个只有本机跑得通的测试。
 *
 * <h2>验的是链路还是数值</h2>
 * 两边都验，但强度不同：「几何非空、骨骼名对得上、未知骨骼被丢弃」是<b>结构不变量</b>，
 * 一旦哪天解析器改了分派就会立刻红；而 {@code (0,2,0)} 这类插值中点是<b>算术不变量</b>，
 * 它同时锁住了「无头环境真的跑的是库的代码」这一前提（自己算一遍就测不出回归了）。
 * 旋转只断言角度量值，不断言符号：符号来自 {@code (-x,+y,-z)} 的装载期约定，
 * 那属于要跟真实 GeckoLib 导出件在游戏内比对的范畴，不该由一个合成用例锁死。
 */
final class SelfTest {
    private static final float EPS = 1.0E-3F;

    private final PrintStream out;
    private final List<String> failedCases = new ArrayList<>();
    private int passed;
    private int failed;

    SelfTest(PrintStream out) {
        this.out = out;
    }

    int passed() {
        return this.passed;
    }

    int failed() {
        return this.failed;
    }

    /** 失败用例名（带 detail）；MCP 的 {@code run_selftest} 拿它直接说哪条红了。 */
    List<String> failedCases() {
        return this.failedCases;
    }

    /** @return 失败用例数 */
    int run(Path work) throws IOException {
        Path packRoot = work.resolve("selftest-pack");
        Files.createDirectories(packRoot.resolve("assets/objtest/models/entity"));
        Files.createDirectories(packRoot.resolve("assets/objtest/other/entity"));
        Path stage = work.resolve("selftest-stage");
        Files.createDirectories(stage);

        writeAssets(packRoot);

        LogSink sink = new LogSink();
        sink.attach();
        if (sink.note() != null) {
            line("note", sink.note());
        }

        HeadlessEnv env = HeadlessEnv.over(packRoot);
        try {
            Inspector inspector = new Inspector(env, stage, false, sink);
            pngRoundTrip(packRoot);
            objCube(env, packRoot);
            diskObj(work);
            textureResolution(env, inspector, packRoot);
            geoSkeleton(env, packRoot);
            geoTopLevelCubes(inspector, packRoot);
            animationPairing(env, packRoot);
            pairModelTranslation(env, stage, packRoot);
            missingFile(env, packRoot);
            animationSuffixGoesToJavaModel(env, packRoot);
            stagedIdsAreUnique(env, stage, packRoot);
            unaddressableFileName(inspector, work);
            embeddedBbTextureNotMissing(inspector, packRoot);
            trulyMissingTextureStillReported(inspector, packRoot);
            overlayAndCompletion(packRoot);
            blockDeclarationParse();
            multipartOrAndWhen();
            skinWeightsLoader(env, packRoot);
            uvScrollOptionsDefault();
            vanillaJsonElementAnimation(env, packRoot);
        } finally {
            env.close();
        }
        // 放置副本的落盘层探针坐在被测包里（同一个 package），这里只负责把它的结果并进同一份计数：
        // 不能出现 selftest 绿着而 placement.json 读回坏掉的情况。探针也自带 main()，想单跑用 place-check.ps1。
        for (PlacementStoreChecks.Finding finding : PlacementStoreChecks.run(work.resolve("placement-probe"))) {
            check(finding.name(), finding.pass(), finding.detail());
        }
        line("passed", this.passed);
        line("failed", this.failed);
        raw("result=" + (this.failed == 0 ? "ok" : "failed"));
        return this.failed;
    }

    // ------------------------------------------------------------------
    // 用例
    // ------------------------------------------------------------------

    private void pngRoundTrip(Path packRoot) throws IOException {
        Path png = packRoot.resolve("assets/objtest/models/entity/cube.png");
        byte[] bytes = Files.readAllBytes(png);
        PngInfo info = PngInfo.of(bytes);
        check("png_header", info != null && info.width() == 16 && info.height() == 8,
                "expect=16x8 actual=" + info);
        check("png_signature", PngInfo.looksLikePng(bytes), "looksLikePng=false");
    }

    private void diskObj(Path work) throws IOException {
        Path base = Files.createDirectories(work.resolve("直读 OBJ"));
        Path mtls = Files.createDirectories(base.resolve("材质 文件夹"));
        Path png = base.resolve("贴图 01.png");
        writePng(png, 8, 4);
        writePng(work.resolve("outside.png"), 4, 4);
        Files.writeString(mtls.resolve("主 材质.mtl"), """
                newmtl 带 图
                map_Kd -s 1 1 1 ..\\贴图 01.png
                """);
        Files.writeString(base.resolve("other.mtl"), """
                newmtl plain
                Kd 0.5 0.25 1
                map_Kd ../outside.png
                """);
        Path obj = base.resolve("模型 01.OBJ");
        Files.writeString(obj, "\uFEFF" + """
                mtllib "材质 文件夹/主 材质.mtl" other.mtl missing.mtl
                v 0 0 0
                v 1 0 0
                v 0 1 0
                v 1 1 0
                usemtl 带 图
                f 1 2 3
                usemtl plain
                f 2 4 3
                """);
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("objtest", "dev/sample.obj");
        BbTextureStore store = new BbTextureStore();
        ObjGeometry g = LooseObjLoader.parse(obj, id, ObjParseOptions.DEFAULT, store);
        check("disk_obj_multi_mtl", g.triangleCount() == 2 && g.groups().size() == 2, "groups=" + g.groups().size());
        ObjMaterial first = g.groups().getFirst().material();
        ObjMaterial last = g.groups().getLast().material();
        check("disk_obj_relative_png", first.hasColorTexture()
                && java.util.Arrays.equals(store.bytesOf(first.colorTexture()), Files.readAllBytes(png)), first.toString());
        check("disk_obj_local_only", !last.hasColorTexture() && nearly(last.diffuse().x, 0.5F), last.toString());
        writePng(png, 4, 8);
        ObjGeometry changed = LooseObjLoader.parse(obj, id, ObjParseOptions.builder().scale(2).build(), store);
        ResourceLocation tex = changed.groups().getFirst().material().colorTexture();
        check("disk_obj_reload", tex != null && tex.equals(first.colorTexture())
                && java.util.Arrays.equals(store.bytesOf(tex), Files.readAllBytes(png)), "reload=" + tex);
        check("disk_obj_scale", nearly(changed.bounds().size().x, 2), "bounds=" + changed.bounds());
        Files.writeString(obj, cubeObj().replace("mtllib cube.mtl", "mtllib absent.mtl"));
        ObjGeometry missing = LooseObjLoader.parse(obj, id, ObjParseOptions.DEFAULT, store);
        check("disk_obj_missing_material", missing.triangleCount() == 12
                && !missing.groups().getFirst().material().hasColorTexture(), "triangles=" + missing.triangleCount());
    }

    private void objCube(HeadlessEnv env, Path packRoot) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("objtest", "models/entity/cube.obj");
        ObjGeometry geometry;
        try {
            geometry = env.loadModel(id, null);
        } catch (RuntimeException e) {
            check("obj_parses", false, "threw=" + e.getClass().getName() + " msg=" + e.getMessage());
            return;
        }
        // 立方体 6 面 × 2 三角形；去重开着时顶点 24，关掉时 36，两者都是正确行为
        int tris = geometry.triangleCount();
        int verts = geometry.vertexCount();
        check("obj_triangles", tris == 12, "expect=12 actual=" + tris);
        check("obj_vertices", verts >= 24 && verts <= 36, "expect=24..36 actual=" + verts);
        Vector3f size = geometry.bounds().size();
        check("obj_bounds", nearly(size.x, 2.0F) && nearly(size.y, 2.0F) && nearly(size.z, 2.0F),
                "expect=2,2,2 actual=" + Inspector.fmt(size));
        boolean finite = true;
        for (float value : geometry.vertices()) {
            if (!Float.isFinite(value)) {
                finite = false;
                break;
            }
        }
        check("obj_finite", finite, "non_finite_present");
    }

    /**
     * MTL 里写裸文件名时，库要按候选路径找到同目录贴图。
     *
     * <p>断言写成「必须有正向证据」而不是「没报错就算过」：解析失败的报告里同样不含
     * {@code texture_missing}，那样这条用例会在解析器直接坏掉的情况下悄悄放过。
     */
    private void textureResolution(HeadlessEnv env, Inspector inspector, Path packRoot) {
        Path obj = packRoot.resolve("assets/objtest/models/entity/cube.obj");
        Report rep = new Report("tex", this.out);
        Map<String, Integer> tally = new TreeMap<>();
        rep.attachTally(tally);
        Inspector.Outcome outcome;
        try {
            outcome = inspector.model(obj, null, null, rep);
        } catch (IOException e) {
            check("texture_resolution", false, "io=" + e);
            return;
        }
        List<String> resolved = new ArrayList<>();
        for (ObjMaterial material : env.loadModel(
                ResourceLocation.fromNamespaceAndPath("objtest", "models/entity/cube.obj"), null)
                .distinctMaterials()) {
            ResourceLocation color = material.colorTexture();
            PngInfo info = color == null ? null : PngInfo.of(env, color);
            if (info != null) {
                resolved.add(color + "@" + info);
            }
        }
        check("texture_resolution", outcome.ran() && !resolved.isEmpty() && !tally.containsKey("texture_missing"),
                "resolved=" + resolved + " rules=" + tally.keySet());
        check("uv_normalized_for_obj", outcome.ran() && !tally.containsKey("parse_failed")
                && !tally.containsKey("uv_not_normalized") && !tally.containsKey("uv_out_of_sheet"),
                "ran=" + outcome.ran() + " rules=" + tally.keySet());
    }

    private void geoSkeleton(HeadlessEnv env, Path packRoot) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("objtest", "models/entity/test.geo.json");
        ObjGeometry geometry;
        try {
            geometry = env.loadModel(id, null);
        } catch (RuntimeException e) {
            check("geo_parses", false, "threw=" + e);
            return;
        }
        check("geo_parses", !geometry.isMissing() && geometry.vertexCount() > 0,
                "verts=" + geometry.vertexCount() + " tris=" + geometry.triangleCount());
        // geo 的立方体尺寸以「像素」为单位，presetBlockbench 的 1/16 应把它换成格
        Vector3f size = geometry.bounds().size();
        check("geo_unit", nearly(size.x, 0.125F) && nearly(size.y, 0.125F) && nearly(size.z, 0.125F),
                "expect=0.125 actual=" + Inspector.fmt(size));
        AnimationResource embedded = geometry.embeddedAnimation();
        if (embedded == null) {
            check("geo_skeleton", false, "embedded absent：bones[] 没被导出成骨架");
            return;
        }
        Skeleton skeleton = embedded.skeleton();
        check("geo_skeleton", skeleton.boneCount() == 3 && skeleton.hasBone("lid") && skeleton.hasBone("root"),
                "bones=" + skeleton.boneCount() + " names=" + skeleton.boneNames());
        check("geo_hierarchy", skeleton.parent(skeleton.boneIndex("lid")) == skeleton.boneIndex("root"),
                "parent(lid)=" + skeleton.parent(skeleton.boneIndex("lid")));
    }

    /** cubes 挂在 geometry 顶层：解析器读不到，但工具必须把原因说出来，而不是只丢一个 empty_mesh。 */
    private void geoTopLevelCubes(Inspector inspector, Path packRoot) throws IOException {
        Report rep = new Report("badgeo", this.out);
        Map<String, Integer> tally = new TreeMap<>();
        rep.attachTally(tally);
        Inspector.Outcome outcome = inspector.model(
                packRoot.resolve("assets/objtest/models/entity/bad.geo.json"), null, null, rep);
        check("geo_top_level_cubes_reported", outcome.ran() && tally.containsKey("cubes_outside_bones"),
                "ran=" + outcome.ran() + " rules=" + tally.keySet());
    }

    /** 骨骼失配 + 线性插值中点：这两件事一起才说明「动画确实挂到了几何骨架上」。 */
    private void animationPairing(HeadlessEnv env, Path packRoot) {
        ResourceLocation geoId = ResourceLocation.fromNamespaceAndPath("objtest", "models/entity/test.geo.json");
        ResourceLocation animId = ResourceLocation.fromNamespaceAndPath("objtest", "models/entity/test.animation.json");
        ObjGeometry geometry;
        try {
            geometry = env.loadModel(geoId, null);
        } catch (RuntimeException e) {
            check("anim_setup", false, "geo threw=" + e);
            return;
        }
        env.pair(animId, geoId);
        AnimationResource resource;
        try {
            resource = env.loadAnimation(animId);
        } catch (IOException | RuntimeException e) {
            check("anim_loads", false, "threw=" + e);
            return;
        }
        if (resource == null || geometry.embeddedAnimation() == null) {
            check("anim_loads", false, "resource=" + resource);
            return;
        }
        check("anim_same_skeleton", resource.skeleton() == geometry.embeddedAnimation().skeleton(),
                "skeleton identity broken");
        AnimationClip clip = resource.clip("animation.test.act");
        check("clip_full_and_short_name", clip != null && resource.clip("act") != null,
                "clips=" + resource.clipNames());
        if (clip == null) {
            return;
        }
        StringBuilder bones = new StringBuilder();
        for (BoneTrack track : clip.tracks()) {
            bones.append(track.boneName()).append(' ');
        }
        check("unknown_bone_dropped", bones.indexOf("lid") >= 0 && bones.indexOf("ghost") < 0,
                "tracks=" + bones.toString().trim());

        Skeleton skeleton = resource.skeleton();
        int lid = skeleton.boneIndex("lid");
        AnimationPlayer player = new AnimationPlayer(resource);
        player.play("animation.test.act");
        player.pause();
        // pose.translation/rotation 返回的是内部缓冲的活引用，下一次 setTime 就覆盖，先拷一份
        player.setTime(0.5F);
        Vector3f mid = new Vector3f(player.pose().translation(lid));
        // geo position 以文件单位（像素）书写，装载时按模型空间解析 scale（此处 1/16）换算成格
        check("position_midpoint", nearly(mid.x, 0.0F) && nearly(mid.y, 2.0F / 16.0F) && nearly(mid.z, 0.0F),
                "expect=0,0.125,0 actual=" + Inspector.fmt(mid));
        // 循环剪辑的 resolveTime 会把 t==duration 折回 0（见 AnimationClip#resolveTime），所以下面
        // 用 0.99 逼近末帧；把这条当成意外发现的人请先看紧随其后的 loop_wraps_end_to_start
        Vector3f late = eulerAt(player, lid, 0.99F);
        check("rotation_magnitude", Math.abs(Math.abs(late.z) - 50.0F) < 0.75F
                && nearly(late.x, 0.0F) && nearly(late.y, 0.0F), "expect=|50| actual=" + Inspector.fmt(late));
        Vector3f wrapped = eulerAt(player, lid, 1.0F);
        check("loop_wraps_end_to_start", nearly(wrapped.z, 0.0F), "t=1.0 rot=" + Inspector.fmt(wrapped));
        AnimationPlayer again = new AnimationPlayer(resource);
        again.play("animation.test.act");
        again.pause();
        again.setTime(0.5F);
        Vector3f repeat = new Vector3f(again.pose().translation(lid));
        check("sampling_deterministic", nearly(repeat.y, mid.y) && nearly(repeat.x, mid.x)
                && nearly(repeat.z, mid.z), "first=" + Report.f(mid.y) + " second=" + Report.f(repeat.y));
    }

    /** 定格采样一个时刻的欧拉角（度）；只读不写，不会遗留状态。 */
    private static Vector3f eulerAt(AnimationPlayer player, int bone, float t) {
        player.setTime(t);
        return ObjMath.quaternionToEulerDegrees(player.pose().rotation(bone));
    }

    /**
     * {@link Pair} 层的回归：采到的「渲染器真正乘到顶点上的平移」必须真的会动。
     *
     * <p>这条以前恒为 0：joml 的 {@code Matrix4f} 平移在 {@code m30/m31/m32}，而代码读的是
     * {@code m03/m13/m23}（那是第四列，仿射矩阵里恒为 0,0,0,1）。读错列不会报错，只会让
     * 「动画到底有没有作用到顶点」这一步静默变成常量——而它正是这个校验台存在的理由。
     * 所以断言留在 {@code selftest} 里，而不是只在 MCP 冒烟脚本里。
     */
    private void pairModelTranslation(HeadlessEnv env, Path stage, Path packRoot) {
        Path model = packRoot.resolve("assets/objtest/models/entity/test.geo.json");
        Path animation = packRoot.resolve("assets/objtest/models/entity/test.animation.json");
        Report rep = new Report("selftest_pair", null);
        Pair pair = new Pair(env, stage);
        try {
            pair.run(model, animation, null, null, "lid", "0,0.5,1", false, false, false, rep);
        } catch (IOException | RuntimeException e) {
            check("pair_model_trans", false, "threw=" + e.getClass().getName() + " msg=" + e.getMessage());
            return;
        }
        float[] peak = null;
        int frames = 0;
        for (Pair.Motion motion : pair.motions()) {
            for (Pair.Frame frame : motion.frames()) {
                frames++;
                float[] t = frame.modelTranslation();
                if (peak == null || magnitude(t) > magnitude(peak)) {
                    peak = t;
                }
            }
        }
        check("pair_model_trans", peak != null && magnitude(peak) > 1.0E-4F && frames >= 3,
                "frames=" + frames + " peak=" + vec(peak) + " errors=" + rep.errors());
    }

    private static float magnitude(float[] v) {
        return Math.abs(v[0]) + Math.abs(v[1]) + Math.abs(v[2]);
    }

    private static String vec(float[] v) {
        return v == null ? "none" : Report.f(v[0]) + "," + Report.f(v[1]) + "," + Report.f(v[2]);
    }

    private void missingFile(HeadlessEnv env, Path packRoot) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("objtest", "models/entity/nope.obj");
        try {
            env.loadModel(id, null);
            check("missing_file_throws", false, "no exception");
        } catch (ObjParseException expected) {
            check("missing_file_throws", true, "ok");
        } catch (RuntimeException e) {
            check("missing_file_throws", false, "wrong type=" + e.getClass().getName());
        }
    }

    /**
     * 记录一条既有行为：{@code .animation.json} 会被 {@code VanillaJsonFormatParser} 当成模型认领
     * （{@code GeoAnimationFormat} 只在动画链里生效）。这条一旦变红，说明分派规则改了，
     * 使用方的 {@code register()} 语义也就跟着变了，必须重新对文档。
     */
    private void animationSuffixGoesToJavaModel(HeadlessEnv env, Path packRoot) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("objtest", "models/entity/test.animation.json");
        var parser = env.select(id);
        check("animation_suffix_claimed_by_java_model",
                parser != null && parser.getClass().getSimpleName().contains("VanillaJson"),
                "parser=" + (parser == null ? "none" : parser.getClass().getSimpleName()));
    }

    private void stagedIdsAreUnique(HeadlessEnv env, Path stage, Path packRoot) throws IOException {
        HeadlessEnv.Located first = HeadlessEnv.locate(
                packRoot.resolve("assets/objtest/models/entity/dup.obj"), null, stage);
        HeadlessEnv.Located second = HeadlessEnv.locate(
                packRoot.resolve("assets/objtest/other/entity/dup.obj"), null, stage);
        check("staged_ids_unique", !first.id().equals(second.id()),
                "both=" + first.id());
        // 暂存后必须真能读到，否则「散装文件」这条通路等于没测
        check("staged_readable", env.resources().getResource(second.id()).isPresent(),
                "missing=" + second.id());
    }

    /**
     * 文件在磁盘上存在，但名字转不出合法的 {@code ResourceLocation}。
     *
     * <p>这不是理论用例：批扫 {@code E:\BR_RP} 时，一件名为 {@code steel_pickaxe,animation.json}
     * 的文件让整轮刚起步就崩退，一个结论也没拿到。现在它必须降级成一条 finding 并继续，
     * 而不是带着堆栈从 {@code Audit} 的循环里抛穿。这一步冒烟脚本挡不住（夹具名都是干净的），
     * 只有跑过真实目录才知道。
     */
    private void unaddressableFileName(Inspector inspector, Path work) throws IOException {
        Path dir = work.resolve("loose-unaddressable");
        Files.createDirectories(dir);
        Path file = dir.resolve("bad,name.geo.json");
        Files.writeString(file, "{\"format_version\":\"1.12.0\"}", StandardCharsets.UTF_8);
        Report rep = new Report("unaddressable", this.out);
        Map<String, Integer> tally = new TreeMap<>();
        rep.attachTally(tally);
        boolean threw = false;
        boolean ran = false;
        try {
            ran = inspector.model(file, null, null, rep).ran();
        } catch (IOException | RuntimeException e) {
            threw = true;
        }
        check("unaddressable_is_finding", !threw && !ran && tally.containsKey("path_not_addressable"),
                "threw=" + threw + " ran=" + ran + " rules=" + tally.keySet());
    }

    // ------------------------------------------------------------------
    // 合成资源
    // ------------------------------------------------------------------

    private static void writeAssets(Path packRoot) throws IOException {
        Path entity = packRoot.resolve("assets/objtest/models/entity");
        Path other = packRoot.resolve("assets/objtest/other/entity");
        Files.writeString(entity.resolve("cube.mtl"), """
                newmtl mat_a
                Kd 1.0 1.0 1.0
                map_Kd cube.png
                """, StandardCharsets.UTF_8);
        Files.writeString(entity.resolve("cube.obj"), cubeObj(), StandardCharsets.UTF_8);
        writePng(entity.resolve("cube.png"), 16, 8);
        Files.writeString(entity.resolve("test.geo.json"), """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [
                    {
                      "description": {
                        "identifier": "geometry.objtest",
                        "texture_width": 16,
                        "texture_height": 8
                      },
                      "bones": [
                        {
                          "name": "root",
                          "pivot": [0, 0, 0],
                          "cubes": [
                            { "origin": [-1, 0, -1], "size": [2, 2, 2], "uv": [0, 0] }
                          ]
                        },
                        { "name": "lid", "parent": "root", "pivot": [0, 8, 0] },
                        { "name": "body", "parent": "root" }
                      ]
                    }
                  ]
                }
                """, StandardCharsets.UTF_8);
        // 同一个方块写在 geometry 层：vanilla 手写风格，GeoJsonParser 不认，验证 traps 规则
        Files.writeString(entity.resolve("bad.geo.json"), """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [
                    {
                      "description": {
                        "identifier": "geometry.objtest.bad",
                        "texture_width": 16,
                        "texture_height": 8
                      },
                      "bones": [
                        { "name": "root", "pivot": [0, 0, 0] }
                      ],
                      "cubes": [
                        { "origin": [-1, 0, -1], "size": [2, 2, 2], "uv": [0, 0] }
                      ]
                    }
                  ]
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(entity.resolve("test.animation.json"), """
                {
                  "format_version": "1.8.0",
                  "animations": {
                    "animation.test.act": {
                      "loop": true,
                      "animation_length": 1.0,
                      "bones": {
                        "lid": {
                          "position": { "0.0": [0, 0, 0], "1.0": [0, 4, 0] },
                          "rotation": { "0.0": [0, 0, 0], "1.0": [0, 0, -50] }
                        },
                        "ghost": { "position": [1, 2, 3] }
                      }
                    }
                  }
                }
                """, StandardCharsets.UTF_8);
        // 两个不同目录里的同名文件：用来验证暂存 id 不会互相覆盖
        Files.writeString(entity.resolve("dup.obj"), dupObj(), StandardCharsets.UTF_8);
        Files.writeString(other.resolve("dup.obj"), dupObj(), StandardCharsets.UTF_8);
    }

    private static String dupObj() {
        return """
                o dup
                v 0 0 0
                v 1 0 0
                v 0 1 0
                vn 0 0 1
                vt 0 0
                vt 1 0
                vt 0 1
                f 1/1/1 2/2/1 3/3/1
                """;
    }

    /** 边长 2 的原点立方体，逐面给出 v/vt/vn，故意让相邻面共享空间点以考验去重。 */
    private static String cubeObj() {
        float[][] faces = {
                {0, 0, 1, -1, -1, 1, 1, -1, 1, 1, 1, 1, -1, 1, 1},
                {0, 0, -1, 1, -1, -1, -1, -1, -1, -1, 1, -1, 1, 1, -1},
                {-1, 0, 0, -1, -1, -1, -1, -1, 1, -1, 1, 1, -1, 1, -1},
                {1, 0, 0, 1, -1, 1, 1, -1, -1, 1, 1, -1, 1, 1, 1},
                {0, 1, 0, -1, 1, 1, 1, 1, 1, 1, 1, -1, -1, 1, -1},
                {0, -1, 0, -1, -1, -1, 1, -1, -1, 1, -1, 1, -1, -1, 1},
        };
        float[][] uvs = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        StringBuilder sb = new StringBuilder();
        sb.append("# generated by objtools selftest\n");
        sb.append("mtllib cube.mtl\no cube\n");
        for (float[] face : faces) {
            for (int corner = 0; corner < 4; corner++) {
                int base = 3 + corner * 3;
                sb.append("v ").append(ascii(face[base])).append(' ').append(ascii(face[base + 1])).append(' ')
                        .append(ascii(face[base + 2])).append('\n');
            }
        }
        for (float[] uv : uvs) {
            sb.append("vt ").append(ascii(uv[0])).append(' ').append(ascii(uv[1])).append('\n');
        }
        for (float[] face : faces) {
            sb.append("vn ").append(ascii(face[0])).append(' ').append(ascii(face[1])).append(' ')
                    .append(ascii(face[2])).append('\n');
        }
        sb.append("usemtl mat_a\n");
        // v 与 vn 按面分块（每面 4 个），vt 全局共用 4 个，故三角化时只复用 vt 序号
        for (int f = 0; f < faces.length; f++) {
            int b = f * 4 + 1;
            sb.append("f ").append(b).append("/1/").append(f + 1)
                    .append(' ').append(b + 1).append("/2/").append(f + 1)
                    .append(' ').append(b + 2).append("/3/").append(f + 1).append('\n');
            sb.append("f ").append(b).append("/1/").append(f + 1)
                    .append(' ').append(b + 2).append("/3/").append(f + 1)
                    .append(' ').append(b + 3).append("/4/").append(f + 1).append('\n');
        }
        return sb.toString();
    }

    private static String ascii(float value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static void writePng(Path target, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int x = 0; x < width; x++) {
            for (int y = 0; y < height; y++) {
                image.setRGB(x, y, 0xFF808080);
            }
        }
        Files.createDirectories(target.getParent());
        if (!ImageIO.write(image, "png", target.toFile())) {
            throw new IOException("PNG writer unavailable");
        }
    }

    // ------------------------------------------------------------------
    // 断言与输出
    // ------------------------------------------------------------------

    private static boolean nearly(float a, float b) {
        return Math.abs(a - b) <= EPS;
    }


    private void embeddedBbTextureNotMissing(Inspector inspector, Path packRoot) throws IOException {
        // Minimal bbmodel with one internal:true embedded PNG (1x1).
        Path bb = packRoot.resolve("assets/objtest/models/entity/embed.bbmodel");
        Files.createDirectories(bb.getParent());
        String pngB64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";
        String json = """
                {
                  "meta": {"format_version": "4.5"},
                  "resolution": {"width": 16, "height": 16},
                  "elements": [{
                    "name": "cube",
                    "from": [0, 0, 0],
                    "to": [16, 16, 16],
                    "faces": {
                      "north": {"uv": [0, 0, 16, 16], "texture": 0},
                      "south": {"uv": [0, 0, 16, 16], "texture": 0},
                      "east": {"uv": [0, 0, 16, 16], "texture": 0},
                      "west": {"uv": [0, 0, 16, 16], "texture": 0},
                      "up": {"uv": [0, 0, 16, 16], "texture": 0},
                      "down": {"uv": [0, 0, 16, 16], "texture": 0}
                    }
                  }],
                  "textures": [{
                    "name": "embed",
                    "internal": true,
                    "source": "data:image/png;base64,%s"
                  }]
                }
                """.formatted(pngB64);
        Files.writeString(bb, json);
        Report rep = new Report("embed_bb", this.out);
        Map<String, Integer> tally = new TreeMap<>();
        rep.attachTally(tally);
        Inspector.Outcome outcome = inspector.model(bb, null, null, rep);
        check("embedded_bb_parses", outcome.ran() && !tally.containsKey("parse_failed"),
                "ran=" + outcome.ran() + " rules=" + tally.keySet());
        check("embedded_bb_no_texture_missing", outcome.ran() && !tally.containsKey("texture_missing"),
                "rules=" + tally.keySet());
    }

    private void trulyMissingTextureStillReported(Inspector inspector, Path packRoot) throws IOException {
        // External (non-internal) bbmodel texture path that is not in the pack -> texture_missing.
        Path bb = packRoot.resolve("assets/objtest/models/entity/missing_ext.bbmodel");
        Files.createDirectories(bb.getParent());
        String json = """
                {
                  "meta": {"format_version": "4.5"},
                  "resolution": {"width": 16, "height": 16},
                  "elements": [{
                    "name": "cube",
                    "from": [0, 0, 0],
                    "to": [16, 16, 16],
                    "faces": {
                      "north": {"uv": [0, 0, 16, 16], "texture": 0},
                      "south": {"uv": [0, 0, 16, 16], "texture": 0},
                      "east": {"uv": [0, 0, 16, 16], "texture": 0},
                      "west": {"uv": [0, 0, 16, 16], "texture": 0},
                      "up": {"uv": [0, 0, 16, 16], "texture": 0},
                      "down": {"uv": [0, 0, 16, 16], "texture": 0}
                    }
                  }],
                  "textures": [{
                    "name": "gone",
                    "namespace": "objtest",
                    "folder": "textures",
                    "path": "textures/does_not_exist.png"
                  }]
                }
                """;
        Files.writeString(bb, json);
        Report rep = new Report("missing_ext", this.out);
        Map<String, Integer> tally = new TreeMap<>();
        rep.attachTally(tally);
        Inspector.Outcome outcome = inspector.model(bb, null, null, rep);
        check("missing_external_texture_reported", outcome.ran() && tally.containsKey("texture_missing"),
                "ran=" + outcome.ran() + " rules=" + tally.keySet());
    }

    private void overlayAndCompletion(Path packRoot) {
        Skeleton skeleton = Skeleton.builder()
                .bone("root", null)
                .bone("arm", "root")
                .build();
        BoneTrack.VectorKey[] keys = new BoneTrack.VectorKey[] {
                new BoneTrack.VectorKey(0.0F, new org.joml.Vector3f(0, 0, 0)),
                new BoneTrack.VectorKey(0.2F, new org.joml.Vector3f(0, 1, 0))
        };
        BoneTrack track = new BoneTrack("arm", keys, new BoneTrack.RotationKey[0], new BoneTrack.VectorKey[0]);
        AnimationClip once = new AnimationClip("once", 0.2F, false, 1.0F, java.util.List.of(track));
        AnimationClip idle = new AnimationClip("idle", 1.0F, true, 1.0F, java.util.List.of(track));
        Map<String, AnimationClip> clips = new LinkedHashMap<>();
        clips.put("once", once);
        clips.put("idle", idle);
        AnimationResource res = new AnimationResource(
                ResourceLocation.fromNamespaceAndPath("objtest", "anim/overlay_test"),
                skeleton, clips);
        AnimationPlayer player = res.createPlayer();
        java.util.concurrent.atomic.AtomicReference<String> finished = new java.util.concurrent.atomic.AtomicReference<>();
        player.onFinished((p, name, layer) -> finished.set(layer + ":" + name));
        player.play("idle");
        player.playOverlay("once");
        for (int i = 0; i < 30; i++) {
            player.update(0.05F);
        }
        check("overlay_finished", player.isOverlayFinished(), "overlayFinished=" + player.isOverlayFinished());
        check("overlay_callback", "OVERLAY:once".equals(finished.get()), "got=" + finished.get());
        check("base_still_playing", player.isPlaying() && "idle".equals(player.currentClipName()),
                "playing=" + player.isPlaying() + " clip=" + player.currentClipName());
        // base completion
        AnimationPlayer p2 = res.createPlayer();
        java.util.concurrent.atomic.AtomicBoolean baseDone = new java.util.concurrent.atomic.AtomicBoolean();
        p2.onFinished((p, name, layer) -> {
            if (layer == AnimationPlayer.Layer.BASE) baseDone.set(true);
        });
        p2.play("once");
        for (int i = 0; i < 20; i++) p2.update(0.05F);
        check("base_completion_callback", baseDone.get() && p2.isFinished(),
                "done=" + baseDone.get() + " finished=" + p2.isFinished());
    }

    private void blockDeclarationParse() {
        String json = """
                {
                  "variants": {
                    "": { "mesh": "objtest:models/block/foo.obj", "clip": "idle" },
                    "facing=north": { "mesh": "objtest:models/block/foo.obj", "y": 180 }
                  }
                }
                """;
        var root = com.google.gson.JsonParser.parseString(json);
        var decl = net.objmeshlib.internal.block.BlockMeshDeclarationLoader.parse(
                ResourceLocation.fromNamespaceAndPath("objtest", "foo"), root);
        check("block_decl_is_variants", decl instanceof net.objmeshlib.internal.block.BlockMeshDeclarationLoader.VariantsDeclaration,
                "type=" + decl.getClass().getSimpleName());
        var variants = (net.objmeshlib.internal.block.BlockMeshDeclarationLoader.VariantsDeclaration) decl;
        var choice = variants.choiceForKey("");
        check("block_decl_default_mesh", choice != null && "objtest:models/block/foo.obj".equals(choice.mesh().toString()),
                "choice=" + choice);
        check("block_decl_default_clip", choice != null && "idle".equals(choice.clip()), "clip=" + (choice == null ? null : choice.clip()));
        var north = variants.choiceForKey("facing=north");
        check("block_decl_rot_y", north != null && north.rotY() == 180, "north=" + north);
    }

    private void vanillaJsonElementAnimation(HeadlessEnv env, Path packRoot) throws IOException {
        Path model = packRoot.resolve("assets/objtest/models/entity/spin.json");
        Files.writeString(model, """
                {
                  "texture_size": [16, 16],
                  "textures": { "0": "objtest:models/entity/cube" },
                  "elements": [{
                    "name": "blade",
                    "from": [0, 0, 0],
                    "to": [16, 16, 16],
                    "faces": {
                      "north": {"uv": [0, 0, 16, 16], "texture": "#0"},
                      "south": {"uv": [0, 0, 16, 16], "texture": "#0"},
                      "east": {"uv": [0, 0, 16, 16], "texture": "#0"},
                      "west": {"uv": [0, 0, 16, 16], "texture": "#0"},
                      "up": {"uv": [0, 0, 16, 16], "texture": "#0"},
                      "down": {"uv": [0, 0, 16, 16], "texture": "#0"}
                    }
                  }],
                  "objmeshlib:animation": {
                    "format_version": 1,
                    "animations": {
                      "spin": {
                        "length": 1.0,
                        "loop": true,
                        "bones": {
                          "blade": {
                            "rotation": { "keys": [
                              {"time": 0.0, "value": [0, 0, 0]},
                              {"time": 1.0, "value": [0, 90, 0]}
                            ]}
                          }
                        }
                      }
                    }
                  }
                }
                """);
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("objtest", "models/entity/spin.json");
        ObjGeometry geometry;
        try {
            geometry = env.loadModel(id, null);
        } catch (Exception e) {
            check("vanilla_json_anim_parses", false, "threw=" + e);
            return;
        }
        check("vanilla_json_anim_parses", geometry != null && !geometry.isMissing(), "missing");
        AnimationResource embedded = geometry.embeddedAnimation();
        check("vanilla_json_has_embedded", embedded != null && embedded.clip("spin") != null,
                "embedded=" + embedded);
        if (embedded != null) {
            check("vanilla_json_element_bone", embedded.skeleton().hasBone("blade") && embedded.skeleton().hasBone("root"),
                    "bones=" + embedded.skeleton().boneNames());
        }
    }


    private void multipartOrAndWhen() {
        // OR: either north=true OR east=true
        String orJson = """
                {
                  "OR": [
                    { "north": "true" },
                    { "east": "true" }
                  ]
                }
                """;
        var or = com.google.gson.JsonParser.parseString(orJson);
        check("multipart_or_hit_north",
                net.objmeshlib.internal.block.BlockMeshDeclarationLoader.matchesWhen(or, java.util.Map.of("north", "true", "east", "false")),
                "OR should match north");
        check("multipart_or_hit_east",
                net.objmeshlib.internal.block.BlockMeshDeclarationLoader.matchesWhen(or, java.util.Map.of("north", "false", "east", "true")),
                "OR should match east");
        check("multipart_or_miss",
                !net.objmeshlib.internal.block.BlockMeshDeclarationLoader.matchesWhen(or, java.util.Map.of("north", "false", "east", "false")),
                "OR should miss");

        String andJson = """
                {
                  "AND": [
                    { "north": "true" },
                    { "east": "true" }
                  ]
                }
                """;
        var and = com.google.gson.JsonParser.parseString(andJson);
        check("multipart_and_hit",
                net.objmeshlib.internal.block.BlockMeshDeclarationLoader.matchesWhen(and, java.util.Map.of("north", "true", "east", "true")),
                "AND should match both");
        check("multipart_and_miss",
                !net.objmeshlib.internal.block.BlockMeshDeclarationLoader.matchesWhen(and, java.util.Map.of("north", "true", "east", "false")),
                "AND should miss");

        // 数组值（旧实现 getAsString 会抛）：north 为 ["true","false"] 视为管道 OR
        String arrJson = """
                { "north": ["true", "false"] }
                """;
        var arr = com.google.gson.JsonParser.parseString(arrJson);
        check("multipart_array_value_true",
                net.objmeshlib.internal.block.BlockMeshDeclarationLoader.matchesWhen(arr, java.util.Map.of("north", "true")),
                "array when value should accept true");
        check("multipart_array_value_false",
                net.objmeshlib.internal.block.BlockMeshDeclarationLoader.matchesWhen(arr, java.util.Map.of("north", "false")),
                "array when value should accept false");

        // 完整 multipart 声明解析不抛
        String decl = """
                {
                  "multipart": [
                    {
                      "when": { "OR": [ { "facing": "north" }, { "facing": "south" } ] },
                      "apply": { "mesh": "objtest:models/block/foo.obj", "y": 90 }
                    },
                    {
                      "apply": { "mesh": "objtest:models/block/foo.obj" }
                    }
                  ]
                }
                """;
        var root = com.google.gson.JsonParser.parseString(decl);
        var parsed = net.objmeshlib.internal.block.BlockMeshDeclarationLoader.parse(
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("objtest", "gate"), root);
        check("multipart_decl_type",
                parsed instanceof net.objmeshlib.internal.block.BlockMeshDeclarationLoader.MultipartDeclaration,
                "expected MultipartDeclaration");
        if (parsed instanceof net.objmeshlib.internal.block.BlockMeshDeclarationLoader.MultipartDeclaration mp) {
            check("multipart_decl_parts", mp.partCount() == 2, "parts=" + mp.partCount());
            check("multipart_decl_or_when",
                    mp.partMatches(0, java.util.Map.of("facing", "north")),
                    "part0 should match facing=north");
            check("multipart_decl_or_miss",
                    !mp.partMatches(0, java.util.Map.of("facing", "east")),
                    "part0 should miss facing=east");
            check("multipart_decl_default",
                    mp.partMatches(1, java.util.Map.of("facing", "east")),
                    "part1 has no when → always");
        }
    }

    private void skinWeightsLoader(HeadlessEnv env, Path packRoot) {
        // 2 顶点 × 最多 4 影响；用索引形态避免依赖骨架名
        String json = """
                {
                  "format_version": 1,
                  "bones": [[0, 1, -1, -1], [1, -1, -1, -1]],
                  "weights": [[0.75, 0.25, 0, 0], [1.0, 0, 0, 0]]
                }
                """;
        var weights = net.objmeshlib.api.mesh.SkinWeightLoader.load(
                com.google.gson.JsonParser.parseString(json), 2, null);
        check("skin_vertex_count", weights.vertexCount() == 2, "vc=" + weights.vertexCount());
        check("skin_blend_bone0", weights.boneIndex(0, 0) == 0 && weights.boneIndex(0, 1) == 1,
                "bones0=" + weights.boneIndex(0, 0) + "," + weights.boneIndex(0, 1));
        float w0 = weights.weight(0, 0);
        float w1 = weights.weight(0, 1);
        check("skin_normalized", Math.abs(w0 + w1 - 1.0F) < 1.0e-5F && w0 > 0.7F && w1 > 0.2F,
                "w=" + w0 + "," + w1);
        check("skin_rigid_second", weights.boneIndex(1, 0) == 1 && Math.abs(weights.weight(1, 0) - 1.0F) < 1.0e-5F,
                "v1 bone/weight");

        var empty = net.objmeshlib.api.mesh.ObjGeometry.empty(
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("objtest", "skin_empty"));
        check("skin_empty_geometry", !empty.hasSkinWeights(), "empty should have no skin");
        var attached = empty.withSkinWeights(new net.objmeshlib.api.mesh.SkinWeights.Builder(0).build());
        check("skin_attach_empty", attached.hasSkinWeights() && attached.skinWeights().vertexCount() == 0,
                "attached empty weights");
    }

    private void uvScrollOptionsDefault() {
        var def = net.objmeshlib.api.render.ObjRenderOptions.DEFAULT;
        check("uv_scroll_default_zero", !def.hasUvScroll() && def.uvScrollU() == 0.0F && def.uvScrollV() == 0.0F,
                "default uv scroll must be zero");
        var scrolled = def.toBuilder().uvScroll(0.25F, -0.5F).build();
        check("uv_scroll_set", scrolled.hasUvScroll() && scrolled.uvScrollU() == 0.25F && scrolled.uvScrollV() == -0.5F,
                "u=" + scrolled.uvScrollU() + " v=" + scrolled.uvScrollV());
        var roundtrip = scrolled.toBuilder().build();
        check("uv_scroll_toBuilder", roundtrip.uvScrollU() == 0.25F && roundtrip.uvScrollV() == -0.5F,
                "toBuilder lost uv scroll");
    }

    private void check(String name, boolean condition, String detail) {
        if (condition) {
            this.passed++;
        } else {
            this.failed++;
            this.failedCases.add(name + " " + detail);
        }
        this.out.println("[selftest] case=" + name + " pass=" + condition + " " + detail);
    }

    private void line(String key, Object value) {
        this.out.println("[selftest] " + key + "=" + value);
    }

    private void raw(String text) {
        this.out.println("[selftest] " + text);
    }
}
