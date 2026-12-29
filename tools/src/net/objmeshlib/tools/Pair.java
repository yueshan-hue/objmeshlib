package net.objmeshlib.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.objmeshlib.api.anim.AnimationClip;
import net.objmeshlib.api.anim.AnimationPlayer;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.BoneTrack;
import net.objmeshlib.api.anim.Skeleton;
import net.objmeshlib.api.anim.SkeletonPose;
import net.objmeshlib.api.math.ObjMath;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.mesh.ObjMaterialGroup;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * 几何骨架 × 动画剪辑的交集核对与定格采样。
 *
 * <h2>为什么要额外读一遍原始 JSON</h2>
 * 库把 geo 动画的旋转角度在装载期改写成 {@code (-x, +y, -z)} 再按 ZYX 解旋，
 * {@link BoneTrack} 只暴露求值结果、不暴露声明表。于是「游戏里看到的」和「作者在 Blockbench 里写的」
 * 之间隔了一层约定。要验收这层约定，唯一诚实的做法是：原始文件的数字照抄一份，
 * 库算出的数字另算一份，两行并排放着比。<b>这里不重复任何判定逻辑</b>，只是把两边都摊开。
 *
 * <h2>确定性</h2>
 * {@code play(clip)} 后紧跟 {@code pause()}，再 {@code setTime(t)}：{@code setTime} 内部立刻
 * {@code evaluateInto(pose)}，所以同一个 {@code t} 永远得到同一个姿态，与调用次数、真实帧率无关。
 * 这让两次运行的输出可以直接 {@code fc} / diff，回归才有意义。
 */
final class Pair {
    /** 未指定 {@code --at} 时，每段剪辑均匀采样的帧数。 */
    static final int DEFAULT_FRAMES = 5;
    /** 循环剪辑「末帧前一瞬」的探帧偏移；用来量首末缝（见 {@link #run}）。 */
    static final float LOOP_TAIL = 1.0E-3F;
    /** 原始通道表里要抄出来的三个通道（顺序固定，方便两次运行直接 diff）。 */
    private static final String[] CHANNELS = {"rotation", "position", "scale"};

    /**
     * 一帧里某根骨骼的姿态。文本行 {@code bone=} 与本记录同源，判据不许再算第二遍。
     *
     * @param modelTranslation {@code SkeletonPose#modelMatrix} 的平移分量（渲染器真正乘到顶点上的那个）
     */
    record Frame(String clip, float time, String bone, float[] translation, float[] eulerDegrees,
            float[] scale, float[] modelTranslation, boolean finite) {
    }

    /** 一帧整模的世界包围盒，口径与 {@code ObjMeshRenderer} 一致。 */
    record WorldBox(String clip, float time, float[] min, float[] max, boolean finite) {
    }

    /** 一段剪辑的完整采样结果；{@link AnimSampler} 与 MCP 的 JSON 都只读这里。 */
    record Motion(String clip, float duration, boolean loop, List<Frame> frames, List<WorldBox> boxes,
            List<Frame> loopTail) {
    }

    private final HeadlessEnv env;
    private final Path stageDir;
    private final List<Motion> motions = new ArrayList<>();

    Pair(HeadlessEnv env, Path stageDir) {
        this.env = env;
        this.stageDir = stageDir;
    }

    /** 本轮 {@link #run} 采样到的姿态。CLI 与 MCP 共用同一份数据源，判据才不会分叉。 */
    List<Motion> motions() {
        return this.motions;
    }

    /**
     * @param timesSpec {@code --at} 的原始串（逗号分隔秒数）；为空则按 {@link #DEFAULT_FRAMES} 均分
     * @param rawKeys   是否附带原始 JSON 的关键帧表（对账用）
     * @param table     是否输出逐骨骼矩阵表（排查绑定与蒙皮坐标系时用）
     */
    void run(Path modelFile, Path animFile, @Nullable Path packOverride, @Nullable String clipFilter,
            @Nullable String boneFilter, String timesSpec, boolean rawKeys, boolean table, Report rep)
            throws IOException {
        run(modelFile, animFile, packOverride, clipFilter, boneFilter, timesSpec, rawKeys, table, false, rep);
    }

    /**
     * {@code withBounds} 只给机器读家（MCP 的 {@code sample_animation}）开：逐帧世界包围盒要遍历全部
     * 三角形，放进 CLI 会把人类日志撑爆，也会让逐轮 diff 变脏。
     */
    void run(Path modelFile, Path animFile, @Nullable Path packOverride, @Nullable String clipFilter,
            @Nullable String boneFilter, String timesSpec, boolean rawKeys, boolean table, boolean withBounds,
            Report rep) throws IOException {
        HeadlessEnv.Located model = HeadlessEnv.locate(modelFile, packOverride, this.stageDir);
        HeadlessEnv.Located anim = HeadlessEnv.locate(animFile, packOverride, this.stageDir);
        rep.line("model", model.id());
        rep.line("animation", anim.id());

        ObjGeometry geometry;
        try {
            geometry = this.env.loadModel(model.id(), null);
        } catch (RuntimeException e) {
            rep.error("model_failed " + e.getClass().getName() + ": " + e.getMessage());
            return;
        }
        rep.line("model_verts", geometry.vertexCount());
        rep.line("model_tris", geometry.triangleCount());
        rep.line("model_mesh_bones", geometry.boneNames());
        AnimationResource embedded = geometry.embeddedAnimation();
        if (embedded == null) {
            rep.error("no_skeleton 几何没有 bones[]，动画无处绑定");
            return;
        }
        Skeleton skeleton = embedded.skeleton();
        rep.line("skeleton_bones", skeleton.boneCount());
        rep.line("skeleton_names", skeleton.boneNames());
        rep.line("skeleton_root", skeleton.boneName(skeleton.rootIndex()));

        this.env.pair(anim.id(), model.id());
        AnimationResource resource = this.env.loadAnimation(anim.id());
        if (resource == null) {
            rep.error("anim_unresolved 库返回 null（文件缺失或骨架不可得）");
            return;
        }
        rep.line("same_skeleton", resource.skeleton() == skeleton);
        JsonObject raw = Kinds.readObject(animFile);

        reportBoneIntersection(raw, skeleton, rep);

        if (rawKeys) {
            dumpRawKeyframes(raw, boneFilter, rep);
        }

        List<String> names = selectClips(resource, clipFilter, rep);
        List<String> bones = selectBones(resource, names, boneFilter, skeleton, rep);
        float[] explicit = parseTimes(timesSpec);
        Matrix4f scratch = new Matrix4f();

        for (String clipName : names) {
            AnimationClip clip = resource.clip(clipName);
            float[] times = explicit != null ? explicit : evenSpaced(clip.durationSeconds(), DEFAULT_FRAMES);
            AnimationPlayer player = new AnimationPlayer(resource);
            player.play(clipName);
            player.pause();
            rep.raw("clip " + clipName + " duration=" + Report.f(clip.durationSeconds())
                    + " loop=" + clip.loop() + " samples=" + times.length);
            List<Frame> frames = new ArrayList<>();
            List<WorldBox> boxes = new ArrayList<>();
            boolean hasGeometry = geometry.vertexCount() > 0;
            for (float t : times) {
                sampleTime(clip, clipName, t, player, geometry, skeleton, bones, scratch, table,
                        withBounds && hasGeometry, rep, frames, boxes);
            }
            // 循环剪辑的 t=duration 会被 resolveTime 折回 0，拿它量首末缝永远是 0；
            // 于是额外探一次「末帧前一瞬」。只在机器读家模式算，不进人类日志。
            List<Frame> loopTail = new ArrayList<>();
            if (withBounds && clip.loop() && clip.durationSeconds() > LOOP_TAIL * 2.0F) {
                sampleTime(clip, clipName, clip.durationSeconds() - LOOP_TAIL, player, geometry, skeleton,
                        bones, scratch, false, false, null, loopTail, new ArrayList<>());
            }
            this.motions.add(new Motion(clipName, clip.durationSeconds(), clip.loop(), frames, boxes, loopTail));
        }
    }

    /**
     * 单个时间点的采样：人类日志与机器记录共用同一次求值，不会出现「屏幕上动了、JSON 里没动」。
     *
     * @param echo 打印目标；{@code null} 表示静默探帧（循环首末缝那种补充采样）
     */
    private void sampleTime(AnimationClip clip, String clipName, float t, AnimationPlayer player,
            ObjGeometry geometry, Skeleton skeleton, List<String> bones, Matrix4f scratch, boolean table,
            boolean bounds, @Nullable Report echo, List<Frame> frames, List<WorldBox> boxes) {
        player.setTime(t);
        SkeletonPose pose = player.pose();
        if (echo != null) {
            echo.line("t", Report.f(t) + " resolve=" + Report.f(clip.resolveTime(t)));
        }
        if (bounds) {
            boxes.add(worldBox(clipName, t, geometry, skeleton, pose));
        }
        if (table) {
            if (echo != null) {
                dumpBoneTable(skeleton, pose, scratch, echo);
            }
            return;
        }
        for (String bone : bones) {
            int index = skeleton.boneIndex(bone);
            if (index < 0) {
                if (echo != null) {
                    echo.raw("  bone=" + bone + " absent");
                }
                continue;
            }
            Vector3f translation = pose.translation(index);
            Vector3f euler = ObjMath.quaternionToEulerDegrees(pose.rotation(index));
            Vector3f scale = pose.scale(index);
            pose.modelMatrix(index, scratch);
            Vector3f modelTranslation = translationOf(scratch);
            if (echo != null) {
                echo.raw("  bone=" + bone
                        + " pos=" + Inspector.fmt(translation)
                        + " rot=" + Inspector.fmt(euler)
                        + " scale=" + Inspector.fmt(scale)
                        + " mat_trans=" + Inspector.fmt(modelTranslation));
            }
            frames.add(new Frame(clipName, t, bone, toArray(translation), toArray(euler),
                    toArray(scale), toArray(modelTranslation),
                    isFinite(translation) && isFinite(euler) && isFinite(scale) && isFinite(modelTranslation)));
        }
    }

    /**
     * 实测（joml 1.10.5，{@code .ref/fieldprobe.ps1}）：平移在 {@code m30/m31/m32}（即
     * {@code get(3, 0..2)}），而 {@code m03/m13/m23} 是第四列，对仿射矩阵恒为 0,0,0,1。
     * 早期版本这里取了 {@code m03/m13/m23}，表现为 {@code mat_trans} 无论怎么动都是 0，
     * 直接拿它判「动画没生效」会误定论。统一走 {@code getTranslation} 而不是手拼三个下标，
     * 下次换 joml 版本也不会默默错回去。
     */
    private static Vector3f translationOf(Matrix4f matrix) {
        return matrix.getTranslation(new Vector3f());
    }

    private static float[] toArray(Vector3f v) {
        return new float[] { v.x, v.y, v.z };
    }

    private static boolean isFinite(Vector3f v) {
        return Float.isFinite(v.x) && Float.isFinite(v.y) && Float.isFinite(v.z);
    }

    /** 逐三角形顶点的包围盒，分组矩阵取法与 {@code ObjMeshRenderer} 一致（命中骨骼用 modelMatrix，否则 rootMatrix）。 */
    private static WorldBox worldBox(String clip, float time, ObjGeometry geometry, Skeleton skeleton,
            SkeletonPose pose) {
        float[] vertices = geometry.vertices();
        Vector3f point = new Vector3f();
        Matrix4f boundMatrix = new Matrix4f();
        Matrix4f rootMatrix = new Matrix4f();
        float minX = Float.POSITIVE_INFINITY;
        float minY = minX;
        float minZ = minX;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = maxX;
        float maxZ = maxX;
        boolean finite = true;
        for (ObjMaterialGroup group : geometry.groups()) {
            String bone = group.boneName();
            boolean bound = bone != null && !bone.isEmpty() && skeleton.hasBone(bone);
            Matrix4f matrix = bound ? pose.modelMatrix(bone, boundMatrix) : pose.rootMatrix(rootMatrix);
            for (int triangle = 0; triangle < group.triangleCount(); triangle++) {
                for (int corner = 0; corner < 3; corner++) {
                    int offset = group.index(triangle, corner) * ObjGeometry.STRIDE_FLOATS;
                    matrix.transformPosition(vertices[offset], vertices[offset + 1], vertices[offset + 2], point);
                    if (!isFinite(point)) {
                        finite = false;
                        continue;
                    }
                    if (point.x < minX) minX = point.x;
                    if (point.x > maxX) maxX = point.x;
                    if (point.y < minY) minY = point.y;
                    if (point.y > maxY) maxY = point.y;
                    if (point.z < minZ) minZ = point.z;
                    if (point.z > maxZ) maxZ = point.z;
                }
            }
        }
        if (!finite) {
            return new WorldBox(clip, time, new float[3], new float[3], false);
        }
        return new WorldBox(clip, time, new float[] { minX, minY, minZ }, new float[] { maxX, maxY, maxZ }, true);
    }

    /**
     * 逐骨骼一行：绑定量、动画量、三种矩阵的平移分量全部摊开。
     *
     * <p>{@code globalT} 是骨架根的坐标系，{@code modelT} 是渲染器真正拿去乘顶点的
     * （{@code global × inverseBind}）。两者不一致是正常的：后者在绑定姿态下恰好是单位阵。
     * 怀疑“动画没生效”时先看 animT 有没有发、再看 modelT 是不是跟着动了。
     */
    private static void dumpBoneTable(Skeleton skeleton, SkeletonPose pose, Matrix4f scratch, Report rep) {
        for (int i = 0; i < skeleton.boneCount(); i++) {
            Vector3f animT = new Vector3f(pose.translation(i));
            Vector3f animR = ObjMath.quaternionToEulerDegrees(pose.rotation(i));
            Vector3f animS = new Vector3f(pose.scale(i));
            pose.globalMatrix(i, scratch);
            Vector3f globalT = translationOf(scratch);
            Matrix4f bind = skeleton.bindGlobalMatrix(i);
            Vector3f bindGlobalT = translationOf(bind);
            pose.modelMatrix(i, scratch);
            Vector3f modelT = translationOf(scratch);
            rep.raw("  row i=" + i + " name=" + skeleton.boneName(i)
                    + " parent=" + skeleton.parent(i)
                    + " bindT=" + Inspector.fmt(skeleton.bindTranslation(i))
                    + " pivot=" + Inspector.fmt(zeroIfNull(skeleton.bindPivot(i)))
                    + " animT=" + Inspector.fmt(animT)
                    + " animR=" + Inspector.fmt(animR)
                    + " animS=" + Inspector.fmt(animS)
                    + " globalT=" + Inspector.fmt(globalT)
                    + " bindGlobalT=" + Inspector.fmt(bindGlobalT)
                    + " modelT=" + Inspector.fmt(modelT));
        }
    }

    private static Vector3f zeroIfNull(@Nullable Vector3f v) {
        return v == null ? new Vector3f() : new Vector3f(v);
    }

    /** 动画声明的骨骼名与几何骨架的差集；库只会丢弃并对不上，这里把它显式列出来。 */
    private static void reportBoneIntersection(JsonObject raw, Skeleton skeleton, Report rep) {
        Set<String> declared = new LinkedHashSet<>();
        JsonObject animations = Kinds.childObject(raw, "animations");
        if (animations != null) {
            for (Map.Entry<String, JsonElement> entry : animations.entrySet()) {
                if (!entry.getValue().isJsonObject()) {
                    continue;
                }
                JsonObject bones = Kinds.childObject(entry.getValue().getAsJsonObject(), "bones");
                if (bones != null) {
                    declared.addAll(bones.keySet());
                }
            }
        }
        rep.line("anim_declared_bones", declared);
        List<String> missing = new ArrayList<>();
        for (String bone : declared) {
            if (!skeleton.hasBone(bone)) {
                missing.add(bone);
            }
        }
        if (missing.isEmpty()) {
            rep.line("bone_gap", "none");
        } else {
            rep.error("bone_mismatch " + missing + " 在几何骨架里不存在，这些轨道在游戏里会被静默忽略");
        }
    }

    /** 原始关键帧表：只抄不改，供与下面的求值结果并排比对。 */
    private static void dumpRawKeyframes(JsonObject raw, @Nullable String boneFilter, Report rep) {
        JsonObject animations = Kinds.childObject(raw, "animations");
        if (animations == null) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : animations.entrySet()) {
            if (!entry.getValue().isJsonObject()) {
                continue;
            }
            JsonObject bones = Kinds.childObject(entry.getValue().getAsJsonObject(), "bones");
            if (bones == null) {
                continue;
            }
            for (Map.Entry<String, JsonElement> boneEntry : bones.entrySet()) {
                if (boneFilter != null && !boneFilter.equals(boneEntry.getKey()) || !boneEntry.getValue().isJsonObject()) {
                    continue;
                }
                JsonObject channels = boneEntry.getValue().getAsJsonObject();
                for (String channel : CHANNELS) {
                    JsonElement value = channels.get(channel);
                    if (value != null) {
                        rep.raw("raw clip=" + entry.getKey() + " bone=" + boneEntry.getKey()
                                + " ch=" + channel + " " + describeChannel(value));
                    }
                }
            }
        }
    }

    /** 通道值形态见 {@code GeoAnimationLoader} 的类注释：单值 / {@code 时间→值} 表。 */
    private static String describeChannel(JsonElement value) {
        if (value.isJsonArray()) {
            return "const=" + vector(value.getAsJsonArray());
        }
        if (!value.isJsonObject()) {
            return "scalar=" + value;
        }
        JsonObject object = value.getAsJsonObject();
        if (object.has("vector")) {
            return "const=" + object.get("vector");
        }
        StringBuilder sb = new StringBuilder("keys=");
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            if (!isNumericKey(entry.getKey())) {
                continue;
            }
            parts.add(entry.getKey() + ":" + unwrapValue(entry.getValue()));
        }
        sb.append(parts);
        return sb.toString();
    }

    private static boolean isNumericKey(String key) {
        try {
            Float.parseFloat(key);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static String unwrapValue(JsonElement element) {
        if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            if (object.has("vector")) {
                return object.get("vector").toString();
            }
            if (object.has("post")) {
                return object.get("post").toString();
            }
            if (object.has("pre")) {
                return object.get("pre").toString();
            }
        }
        return element.toString();
    }

    private static String vector(JsonArray array) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < array.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(array.get(i));
        }
        return sb.append(']').toString();
    }

    /**
     * 选出要采样的剪辑，返回的是 {@code play()} 认的那个名字。
     *
     * <p>匹配对象是 {@link AnimationResource#clips()} 的<b>键</b>而不是 {@code clip.name()}：
     * {@code GeoAnimationLoader.putBoth} 会把短名另登一个键（{@code animation.model.walk} 与 {@code walk}
     * 指向同一段）。拿 name() 去比会出现「文件里明明有 walk，工具说找不到」。
     *
     * <p>同一段剪辑的全名与短名只留第一个，否则采样输出会整段重复一遍。
     */
    private List<String> selectClips(AnimationResource resource, @Nullable String filter, Report rep) {
        if (resource.clipNames().isEmpty()) {
            rep.error("no_clips 动画文件解析完但没有一段可用剪辑");
            return List.of();
        }
        List<String> hits = new ArrayList<>();
        List<String> contains = new ArrayList<>();
        Set<AnimationClip> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Map.Entry<String, AnimationClip> entry : resource.clips().entrySet()) {
            String key = entry.getKey();
            if (!seen.add(entry.getValue())) {
                continue;
            }
            if (matches(key, filter)) {
                hits.add(key);
            } else if (filter != null && key.contains(filter)) {
                contains.add(key);
            }
        }
        // Blockbench 的命名习惯并不统一：animation.coffin_open 按点切只有两段，最后一段是
        // coffin_open 而不是 open。所以允许「包含」兜底，但只在唯一命中时采纳，并把解析
        // 结果回显出来——打印的一律是文件里的真名，工具不替作者决定哪段是“那个 open”。
        if (hits.isEmpty() && contains.size() == 1) {
            rep.line("clip_resolved", filter + " -> " + contains.get(0));
            hits.add(contains.get(0));
        } else if (hits.isEmpty() && contains.size() > 1) {
            rep.error("clip_ambiguous " + filter + " 同时命中 " + contains + "，请写全名");
        }
        if (hits.isEmpty() && filter != null) {
            rep.error("clip_not_found " + filter + " 不在 " + resource.clipNames());
        }
        return hits;
    }

    /** 与库同样的三种形式：全名、带点后缀、短名。 */
    private static boolean matches(String key, @Nullable String filter) {
        if (filter == null) {
            return true;
        }
        if (key.equals(filter) || key.endsWith("." + filter)) {
            return true;
        }
        int dot = key.lastIndexOf('.');
        return dot >= 0 && key.substring(dot + 1).equals(filter);
    }

    /** 默认只采样被动画驱动、且与作者关心的那根骨骼，避免几十根骨骼刷屏。 */
    private static List<String> selectBones(AnimationResource resource, List<String> clips,
            @Nullable String filter, Skeleton skeleton, Report rep) {
        if (filter != null) {
            if (!skeleton.hasBone(filter)) {
                rep.error("bone_not_in_skeleton " + filter);
                return List.of();
            }
            return List.of(filter);
        }
        Set<String> out = new LinkedHashSet<>();
        for (String clipName : clips) {
            AnimationClip clip = resource.clip(clipName);
            if (clip == null) {
                continue;
            }
            for (BoneTrack track : clip.tracks()) {
                out.add(track.boneName());
            }
        }
        if (out.isEmpty()) {
            rep.warn("no_tracks 选中的剪辑里没有可用轨道（多半是骨骼名对不上）");
        }
        return new ArrayList<>(out);
    }

    @Nullable
    private static float[] parseTimes(String spec) {
        if (spec == null || spec.isBlank()) {
            return null;
        }
        String[] parts = spec.split(",");
        float[] out = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = Float.parseFloat(parts[i].trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("--at 需要逗号分隔的秒数，收到: " + parts[i], e);
            }
        }
        return out;
    }

    /** 含首末帧的均匀采样点；时长由库决定，工具不猜。 */
    private static float[] evenSpaced(float duration, int frames) {
        int n = Math.max(2, frames);
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            out[i] = duration * i / (n - 1);
        }
        return out;
    }
}
