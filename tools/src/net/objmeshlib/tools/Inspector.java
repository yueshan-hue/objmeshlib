package net.objmeshlib.tools;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.anim.AnimationClip;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.BoneTrack;
import net.objmeshlib.api.anim.Skeleton;
import net.objmeshlib.api.load.IModelParser;
import net.objmeshlib.api.mesh.ObjBounds;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.mesh.ObjMaterial;
import net.objmeshlib.api.mesh.ObjMaterialGroup;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

/**
 * 单文件的取证与陷阱判定。
 *
 * <h2>为什么判据写在这里而不是复用库的告警</h2>
 * 库对坏数据的策略是「降级后继续画」，所以它自己不会报出「尺度像像素单位」「UV 越界」这类
 * <b>结果仍然合法但大概率是作者失误</b>的情况。校验台的价值恰恰在这一层：它站在渲染器之外，
 * 把「能跑」和「跑对了」分开说。所有判据都只报数字与结论，不替作者改文件。
 *
 * <h2>约定</h2>
 * {@code err>} 表示这条资源在真实游戏里必然出问题（空网格、索引越界、贴图找不到）；
 * {@code warn>} 表示可疑但可能是有意的（像素单位、UV 越界、缺失骨骼）。
 */
final class Inspector {
    /** 单项取证结果；成败看 {@code Report} 的计数，这里只带归因信息。 */
    record Outcome(boolean ran, @Nullable String parser) {
    }

    /** 模型单位是「格」。实体/方块模型正常不超过 2 格，留足余量后 8 格即视为异常。 */
    static final float SUSPICIOUS_SPAN = 8.0F;
    /** 归一化 UV 的比较容差：浮点写 1.0 常常是 1.0000001。 */
    private static final float UV_EPSILON = 1.0E-3F;

    private final HeadlessEnv env;
    private final Path stageDir;
    private final boolean verbose;
    @Nullable
    private final LogSink sink;

    Inspector(HeadlessEnv env, Path stageDir, boolean verbose, @Nullable LogSink sink) {
        this.env = env;
        this.stageDir = stageDir;
        this.verbose = verbose;
        this.sink = sink;
    }

    private void drain(Report rep) {
        if (this.sink != null) {
            this.sink.drainLibraryLines(rep);
        }
    }

    // ------------------------------------------------------------------
    // 模型
    // ------------------------------------------------------------------

    /**
     * 解析并 dump 一个模型文件。
     *
     * @return 链路跑通即为 {@code ran=true}（是否合格看 {@code rep} 的计数）
     */
    Outcome model(Path file, @Nullable Path packOverride, @Nullable ObjParseOptions options, Report rep) throws IOException {
        HeadlessEnv.Located located;
        try {
            located = HeadlessEnv.locate(file, packOverride, this.stageDir);
        } catch (HeadlessEnv.Unaddressable e) {
            rep.line("file", file.toAbsolutePath());
            rep.error("path_not_addressable " + e.getMessage() + "；本轮跳过该文件（改成合法的文件名即可重新校核）");
            drain(rep);
            return new Outcome(false, null);
        }
        rep.line("file", file.toAbsolutePath());
        rep.line("id", located.id());
        rep.line("pack_root", located.packRoot());
        rep.line("staged", located.staged());

        if (Kinds.isAnimationPath(located.id().getPath())) {
            rep.warn("animation_as_model " + located.id().getPath() + " 是动画后缀，却按模型解析（会落到 VanillaJsonFormatParser）");
        }
        IModelParser parser = this.env.select(located.id());
        if (parser == null) {
            rep.error("no_parser " + located.id() + " 的后缀不在受支持格式内");
            drain(rep);
            return new Outcome(false, null);
        }
        String parserName = parser.getClass().getSimpleName();
        rep.line("parser", parserName);
        rep.line("priority", parser.priority());
        rep.line("bulk_discoverable", parser.bulkDiscoverable());
        if (!parser.bulkDiscoverable()) {
            rep.warn("not_bulk_discoverable 该 id 不会被 discover() 自动认领，使用方必须逐个 register()");
        }
        ObjParseOptions used = options == null ? parser.defaults() : options;
        echoOptions(rep, used, options == null);

        ObjGeometry geometry;
        long began = System.nanoTime();
        try {
            geometry = this.env.loadModel(located.id(), options);
        } catch (RuntimeException e) {
            rep.error("parse_failed " + e.getClass().getName() + ": " + e.getMessage());
            drain(rep);
            return new Outcome(false, parserName);
        }
        rep.line("elapsed_ms", (System.nanoTime() - began) / 1_000_000L);

        dumpGeometry(geometry, rep);
        checkVertices(geometry, rep);
        checkGeoShape(file, located, geometry, rep);
        checkIndices(geometry, rep);
        checkBounds(geometry, rep);
        checkMaterials(geometry, rep, located.id().getPath().endsWith(".geo.json"));
        checkUv(geometry, rep, used);
        checkSkeletonBinding(geometry, rep);
        AnimationResource embedded = geometry.embeddedAnimation();
        if (embedded == null) {
            rep.line("embedded_clips", "none");
        } else {
            rep.line("embedded", embedded.source());
            animation(embedded, rep, "emb_");
        }
        if (this.verbose) {
            vertexSamples(geometry, rep);
        }
        drain(rep);
        return new Outcome(true, parserName);
    }

    /** 抽几个顶点的原始数值，供与探针 / 游戏内输出逐字段对账。 */
    private static void vertexSamples(ObjGeometry geometry, Report rep) {
        int n = Math.min(3, geometry.vertexCount());
        for (int i = 0; i < n; i++) {
            ObjGeometry.Vertex v = geometry.vertex(i);
            rep.raw("v[" + i + "] pos=" + fmt(v.position()) + " nrm=" + fmt(v.normal())
                    + " uv=" + Report.f(v.uv().x) + "," + Report.f(v.uv().y));
        }
    }

    private static void echoOptions(Report rep, ObjParseOptions options, boolean isFormatDefault) {
        Vector3f offset = options.offset();
        rep.line("options_origin", isFormatDefault ? "parser_defaults" : "explicit");
        rep.line("scale", Report.f(options.scale()));
        rep.line("offset", Report.f(offset.x) + "," + Report.f(offset.y) + "," + Report.f(offset.z));
        rep.line("mirror_z", options.convertToMinecraftSpace());
        rep.line("flip_uv_v", options.flipUvV());
        rep.line("deduplicate", options.deduplicate());
        rep.line("gen_normals", options.generateMissingNormals());
        rep.line("double_sided", options.doubleSided());
    }

    private static void dumpGeometry(ObjGeometry geometry, Report rep) {
        ObjGeometry.Stats stats = geometry.stats();
        rep.line("missing", geometry.isMissing());
        rep.line("verts", geometry.vertexCount());
        rep.line("tris", geometry.triangleCount());
        rep.line("groups", geometry.groups().size());
        rep.line("materials", geometry.distinctMaterials().size());
        rep.line("stats", "raw_faces=" + stats.rawFaces() + " raw_polys=" + stats.rawPolygons()
                + " tris=" + stats.triangles() + " unique=" + stats.uniqueVertices()
                + " reused=" + stats.reusedVertices() + " mtl_defs=" + stats.materialCount());
        ObjBounds bounds = geometry.bounds();
        Vector3f size = bounds.size();
        rep.line("bounds_min", fmt(bounds.min()));
        rep.line("bounds_max", fmt(bounds.max()));
        rep.line("bounds_size", fmt(size));
        rep.line("bounds_radius", Report.f(bounds.radius()));
        for (int i = 0; i < geometry.groups().size(); i++) {
            ObjMaterialGroup group = geometry.groups().get(i);
            ObjMaterial material = group.material();
            rep.raw("group[" + i + "] name=" + emptyToDash(group.name())
                    + " mtl=" + material.name()
                    + " tris=" + group.triangleCount()
                    + " bone=" + emptyToDash(group.boneName())
                    + " tex=" + material.colorTexture()
                    + " alpha=" + Report.f(material.alpha())
                    + " 2sided=" + material.doubleSided());
        }
    }

    /** 顶点数组本身的硬错误：NaN / Inf 会让 VBO 上传后整块模型消失。 */
    private static void checkVertices(ObjGeometry geometry, Report rep) {
        float[] vertices = geometry.vertices();
        int nonFinite = 0;
        int zeroNormals = 0;
        for (int o = 0; o < vertices.length; o += ObjGeometry.STRIDE_FLOATS) {
            for (int k = 0; k < ObjGeometry.STRIDE_FLOATS; k++) {
                if (!Float.isFinite(vertices[o + k])) {
                    nonFinite++;
                    break;
                }
            }
            float nx = vertices[o + 3];
            float ny = vertices[o + 4];
            float nz = vertices[o + 5];
            if (nx * nx + ny * ny + nz * nz < 1.0E-8F) {
                zeroNormals++;
            }
        }
        if (nonFinite > 0) {
            rep.error("non_finite_vertices=" + nonFinite + "（光照与矩阵都会变成 NaN，游戏内表现为整模 invisible）");
        }
        if (geometry.vertexCount() == 0 && !geometry.isMissing()) {
            rep.error("empty_mesh 顶点数为 0，渲染器会安静地什么都不画");
        }
        if (zeroNormals > 0) {
            if (zeroNormals == geometry.vertexCount()) {
                rep.warn("all_normals_zero（无合法法线，光照走默认值；确认解析器的 generateMissingNormals 是否生效）");
            } else {
                rep.warn("zero_normals=" + zeroNormals + "/" + geometry.vertexCount());
            }
        }
    }

    /** 索引越界会在 {@code glBindBuffer} 之后触发 GL 读数越界，是最难查的一类崩溃。 */
    private static void checkIndices(ObjGeometry geometry, Report rep) {
        int verts = geometry.vertexCount();
        int bad = 0;
        for (ObjMaterialGroup group : geometry.groups()) {
            for (int index : group.triangleIndices()) {
                if (index < 0 || index >= verts) {
                    bad++;
                }
            }
        }
        if (bad > 0) {
            rep.error("index_out_of_range=" + bad + "（vertexCount=" + verts + "）");
        }
    }

    private static void checkBounds(ObjGeometry geometry, Report rep) {
        if (geometry.vertexCount() == 0) {
            return;
        }
        Vector3f size = geometry.bounds().size();
        float span = Math.max(size.x, Math.max(size.y, size.z));
        if (span > SUSPICIOUS_SPAN) {
            rep.warn("suspicious_scale span=" + Report.f(span) + "格 超过 " + SUSPICIOUS_SPAN
                    + "，疑似把像素/毫米单位直接当格用（BB 系格式应走 presetBlockbench 的 scale=1/16）");
        }
    }

    /**
     * geo 文件专门的一条：{@code GeoJsonParser} 只遍历 {@code bones[].cubes[]}，写在 geometry 层的
     * {@code cubes}（vanilla 手写风格常见的写法）会被整个丢掉，于是「骨架正常、网格为空」。
     * 光看 {@code empty_mesh} 分不清是没画方块还是写错了位置，而后者才是作者能改的。
     */
    private static void checkGeoShape(Path file, HeadlessEnv.Located located, ObjGeometry geometry, Report rep) {
        if (geometry.vertexCount() > 0 || !located.id().getPath().endsWith(".geo.json")) {
            return;
        }
        boolean topLevel;
        try {
            topLevel = Kinds.declaresTopLevelCubes(Kinds.readObject(file));
        } catch (IOException | RuntimeException unreadable) {
            rep.raw("geo_probe_skipped " + unreadable.getClass().getSimpleName() + ": " + unreadable.getMessage());
            return;
        }
        if (topLevel) {
            rep.error("cubes_outside_bones cubes 写在 minecraft:geometry[] 顶层，解析器只认 bones[].cubes[]，表现为几何为空");
        }
    }

    /**
     * 材质与贴图的存在性。
     *
     * <p>库只记录 {@link ResourceLocation}，真正的缺失要到渲染时才暴露成粉黑格；
     * 这里提前用资源管理器验一遍，顺带把贴图尺寸打出来（UV 越界判定需要它）。
     *
     * <p>{@code geoFormat} 为真时 {@code no_textured_material} 降级成原始行：{@code .geo.json}
     * 里根本没有贴图路径字段，解析器在资源包通路下固定给白图（见 {@code GeoFormatParser} 类
     * 注释）。也就是说只要校核对象是 geo，这条告警必然命中全部文件，把真正能改的问题埋掉；
     * 它描述的是格式边界而不是作者的失误，所以只记录不告警。
     */
    private void checkMaterials(ObjGeometry geometry, Report rep, boolean geoFormat) {
        List<ObjMaterial> materials = geometry.distinctMaterials();
        int textured = 0;
        for (ObjMaterial material : materials) {
            ResourceLocation color = material.colorTexture();
            if (color == null) {
                rep.raw("mtl " + material.name() + " tex=none"
                        + (material.translucent() ? " translucent=true" : ""));
                continue;
            }
            textured++;
            PngInfo info = PngInfo.of(this.env, color);
            if (info == null) {
                // bbmodel 内嵌贴图挂的是合成 id（objmeshlib:bb/...），字节在 BbTextureStore 里，
                // 不在资源包；资源管理器查不到不等于贴图缺失。
                byte[] embedded = this.env.textures().bytesOf(color);
                info = embedded == null ? null : PngInfo.of(embedded);
                if (info == null) {
                    rep.error("texture_missing " + color + "（材质 " + material.name()
                            + " 引用的贴图文件不在资源包里，也不是已登记的内嵌贴图）");
                } else {
                    rep.raw("mtl " + material.name() + " tex=" + color + " size=" + info
                            + " embedded=true");
                }
            } else {
                rep.raw("mtl " + material.name() + " tex=" + color + " size=" + info);
            }
        }
        if (!materials.isEmpty() && textured == 0) {
            if (geoFormat) {
                rep.raw("mtl_note geo.json 不带贴图字段，材质走白图属格式行为，不计为告警");
            } else {
                rep.warn("no_textured_material 全部材质无贴图，游戏内会是纯色 Kd，通常不是作者本意");
            }
        }
    }

    /**
     * UV 分布。存储口径是<b>归一化</b> 0..1（由 {@code .ref/probe} 的像素换算反证），
     * 所以先判口径、再判越界，避免把「像素 UV」误报成越界。
     */
    private static void checkUv(ObjGeometry geometry, Report rep, ObjParseOptions options) {
        float[] vertices = geometry.vertices();
        if (vertices.length == 0) {
            return;
        }
        float minU = Float.POSITIVE_INFINITY, maxU = Float.NEGATIVE_INFINITY;
        float minV = minU, maxV = maxU;
        for (int o = 0; o < vertices.length; o += ObjGeometry.STRIDE_FLOATS) {
            float u = vertices[o + 6];
            float v = vertices[o + 7];
            if (!Float.isFinite(u) || !Float.isFinite(v)) {
                continue;
            }
            if (u < minU) minU = u;
            if (u > maxU) maxU = u;
            if (v < minV) minV = v;
            if (v > maxV) maxV = v;
        }
        rep.line("uv_range", "u=" + Report.f(minU) + ".." + Report.f(maxU)
                + " v=" + Report.f(minV) + ".." + Report.f(maxV));
        boolean normalized = maxU <= 1.0F + UV_EPSILON && maxV <= 1.0F + UV_EPSILON
                && minU >= -UV_EPSILON && minV >= -UV_EPSILON;
        if (!normalized) {
            rep.warn("uv_not_normalized 超出 0..1，解析后口径与库约定不一致（flip_uv_v=" + options.flipUvV() + "）");
            return;
        }
        int outside = 0;
        for (int o = 0; o < vertices.length; o += ObjGeometry.STRIDE_FLOATS) {
            float u = vertices[o + 6];
            float v = vertices[o + 7];
            if (u < -UV_EPSILON || u > 1.0F + UV_EPSILON || v < -UV_EPSILON || v > 1.0F + UV_EPSILON) {
                outside++;
            }
        }
        if (outside > 0) {
            rep.warn("uv_out_of_sheet=" + outside + "/" + geometry.vertexCount() + "（归一化口径下越出血，会采样到相邻像素）");
        }
    }

    /** 分组绑定的骨骼名必须在骨架里存在，否则该分组在蒙皮时会被静默忽略。 */
    private static void checkSkeletonBinding(ObjGeometry geometry, Report rep) {
        Set<String> meshBones = geometry.boneNames();
        if (meshBones.isEmpty()) {
            rep.line("mesh_bones", "none");
            return;
        }
        rep.line("mesh_bones", meshBones.size());
        AnimationResource embedded = geometry.embeddedAnimation();
        if (embedded == null) {
            return;
        }
        Skeleton skeleton = embedded.skeleton();
        List<String> orphans = new ArrayList<>();
        for (String name : meshBones) {
            if (!skeleton.hasBone(name)) {
                orphans.add(name);
            }
        }
        if (!orphans.isEmpty()) {
            rep.error("bone_mismatch 分组引用的骨骼不在骨架里: " + orphans);
        }
    }

    // ------------------------------------------------------------------
    // 动画
    // ------------------------------------------------------------------

    /**
     * dump 一个动画文件。
     *
     * @param modelFile 配对几何；GeckoLib 的骨架在几何里，不给就只是「解析出一堆无主轨道」
     */
    Outcome animation(Path file, @Nullable Path packOverride, @Nullable Path modelFile, Report rep) throws IOException {
        HeadlessEnv.Located located = HeadlessEnv.locate(file, packOverride, this.stageDir);
        rep.line("file", file.toAbsolutePath());
        rep.line("id", located.id());
        ResourceLocation modelId = null;
        if (modelFile != null) {
            HeadlessEnv.Located model = HeadlessEnv.locate(modelFile, packOverride, this.stageDir);
            modelId = model.id();
            rep.line("partner_model", model.id());
            try {
                this.env.loadModel(model.id(), null);
            } catch (RuntimeException e) {
                rep.error("partner_model_failed " + e.getClass().getName() + ": " + e.getMessage());
            }
        } else {
            rep.warn("no_partner_model 未提供配对几何，GeckoLib 路线的骨架将无处可取");
        }
        this.env.pair(located.id(), modelId);

        AnimationResource resource;
        try {
            resource = this.env.loadAnimation(located.id());
        } catch (IOException | RuntimeException e) {
            rep.error("anim_load_failed " + e.getClass().getName() + ": " + e.getMessage());
            drain(rep);
            return new Outcome(false, "AnimationFormat");
        }
        if (resource == null) {
            rep.error("anim_unresolved 库返回 null（文件缺失，或拿不到配对骨架）");
            drain(rep);
            return new Outcome(false, "AnimationFormat");
        }
        rep.line("format", Kinds.animationFlavor(located.id().getPath()));
        animation(resource, rep, "");
        if (resource.clips().isEmpty()) {
            rep.warn("no_clips 解析成功但没有可用剪辑（骨骼名对不上，或 animations 为空）");
        }
        drain(rep);
        return new Outcome(true, "AnimationFormat");
    }

    private void animation(AnimationResource resource, Report rep, String tag) {
        Skeleton skeleton = resource.skeleton();
        rep.line(tag + "bones", skeleton.boneCount());
        if (this.verbose) {
            rep.line(tag + "bone_names", skeleton.boneNames());
        }
        rep.line(tag + "clips", resource.clips().keySet());
        for (AnimationClip clip : distinctClips(resource)) {
            rep.raw(tag + "clip " + clip.name() + " duration=" + Report.f(clip.durationSeconds())
                    + " loop=" + clip.loop() + " speed=" + Report.f(clip.speed())
                    + " tracks=" + clip.tracks().size());
            if (!this.verbose) {
                continue;
            }
            for (BoneTrack track : clip.tracks()) {
                rep.raw(tag + "  track " + track.boneName() + " idx=" + skeleton.boneIndex(track.boneName())
                        + " keys=" + track.keyCount()
                        + " channels=" + channelsOf(track)
                        + " end=" + Report.f(track.endTime())
                        + " order=" + track.rotationOrder());
            }
        }
    }

    /**
     * 按名字去重后的剪辑列表。加载器会把全名和短名各登记一次（{@code putBoth}），
     * {@code clipsOrdered()} 因此每段动画出现两次；采样一遍就够，重复输出只会让两次运行的 diff 变脏。
     */
    static List<AnimationClip> distinctClips(AnimationResource resource) {
        List<AnimationClip> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (AnimationClip clip : resource.clipsOrdered()) {
            if (seen.add(clip.name())) {
                out.add(clip);
            }
        }
        return out;
    }

    /** 关键帧里实际出现过的通道，用来区分「只平移」与「三通道全动画」。 */
    private static String channelsOf(BoneTrack track) {
        StringBuilder sb = new StringBuilder();
        if (track.hasPosition()) sb.append('p');
        if (track.hasRotation()) sb.append('r');
        if (track.hasScale()) sb.append('s');
        return sb.length() == 0 ? "-" : sb.toString();
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    static String fmt(Vector3f v) {
        return Report.f(v.x) + "," + Report.f(v.y) + "," + Report.f(v.z);
    }

    private static String emptyToDash(@Nullable String s) {
        return s == null || s.isEmpty() ? "-" : s;
    }

    static String describe(ObjParseOptions options) {
        return String.format(Locale.ROOT, "scale=%s mirrorZ=%s flipV=%s", Report.f(options.scale()),
                options.convertToMinecraftSpace(), options.flipUvV());
    }
}
