package net.objmeshlib.internal.bb;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.anim.AnimationClip;
import net.objmeshlib.api.anim.AnimationEvent;
import net.objmeshlib.api.anim.BoneTrack;
import net.objmeshlib.api.anim.BoneTrack.RotationKey;
import net.objmeshlib.api.anim.BoneTrack.VectorKey;
import net.objmeshlib.api.anim.Skeleton;
import net.objmeshlib.api.math.ObjMath;
import net.objmeshlib.internal.anim.AnimationEventParser;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static net.objmeshlib.internal.bb.BbModelParser.Hierarchy;
import static net.objmeshlib.internal.bb.BbModelParser.GroupTransform;
import static net.objmeshlib.internal.bb.BbModelParser.arrayOrNull;
import static net.objmeshlib.internal.bb.BbModelParser.bool;
import static net.objmeshlib.internal.bb.BbModelParser.floatOr;
import static net.objmeshlib.internal.bb.BbModelParser.safeFloat;
import static net.objmeshlib.internal.bb.BbModelParser.text;
import org.jetbrains.annotations.ApiStatus;

/**
 * {@code .bbmodel} 内嵌动画（{@code animations[]} + {@code groups[]}）的装载器（内部实现）。
 *
 * <h2>已按 Blockbench 运行时源码与本地 645 个真实工程校准的语义</h2>
 * <ul>
 *     <li>{@code animators} 在全部样本里都是「以目标 uuid 为键的对象」，但数组形态
 *         （{@code [{uuid, keyframes}]}）也一并支持，防止版本差异。</li>
 *     <li>{@code keyframes} 是扁平数组，元素形如
 *         {@code {channel, time, data_points:[{x,y,z}], interpolation, uniform, bezier_*}}；
 *         <b>数值一律可能是字符串</b>，统一走 {@code safeFloat}。</li>
 *     <li>动画值是<b>相对绑定姿态的增量</b>（{@code BoneAnimator} 里是
 *         {@code rotation.x += deg}、{@code position.x += px}、{@code scale.x *= v}），
 *         本库骨架是绝对局部 TRS，因此在装载期折算成绝对值。</li>
 *     <li>旋转在 Blockbench 里始终是「欧拉分量各自插值」，顺序 {@code zyx}，
 *         因此关键帧同时保留欧拉三元组（见 {@link RotationKey#eulerDegrees()}）。</li>
 *     <li>{@code snapping / scope / override / anim_time_update / blend_weight /
 *         start_delay / loop_delay}：与几何无关或需要脚本运行时，忽略并记 debug。</li>
 * </ul>
 *
 * <h2>坐标系换算</h2>
 * 顶点是在模型空间（像素）烘焙完再统一乘 {@code options.scale()} 并可选镜像 Z 的，
 * 而骨架矩阵是「当前全局 × 绑定全局的逆」，所以<b>整体均匀缩放会自行抵消</b>，
 * 但镜像与 {@code options.offset()} 必须共轭进骨架：
 * <ul>
 *     <li>逐骨骼局部变换取 {@code C·T·C}（{@code C = diag(1,1,-1)}）。因为
 *         {@code C·Tr(v)·C = Tr(C·v)}、{@code C·R_x(θ)·C = R_x(-θ)}、
 *         {@code C·R_y(θ)·C = R_y(-θ)}、{@code C·R_z(θ)·C = R_z(θ)}（Z 轴自身被
 *         {@code C} 翻向，两次取反抵消），所以欧拉角换成 {@code (-x, -y, z)}、
 *         {@code pivot / translate} 的 z 取反，轴顺序仍是原顺序。</li>
 *     <li>{@code offset} 只能作用在最外层，因此塞进一根永不参与动画的合成根骨骼：
 *         令 {@code G' = Tr(C·offset)·∏(C·T·C)}，则
 *         {@code modelMatrix = Tr(C·offset)·X·Tr(-C·offset)} 正是需要的共轭形式，
 *         同时让「没绑骨骼的分组」稳定停在单位变换上。</li>
 * </ul>
 *
 * <h2>通道与插值</h2>
 * {@code position / rotation / scale} 完整支持；{@code catmullrom} 交给
 * {@link BoneTrack.Interpolation#CATMULL_ROM}；{@code bezier} 在装载期按句柄烘焙成密集的
 * {@code LINEAR} 子采样（本地语料里 bezier 实际使用 0 处，只有残留句柄字段）；
 * {@code visibility} 解析为 {@link BoneTrack.VisibilityKey}；{@code effect / particle / sound / timeline} 解析为 {@link AnimationEvent}。
 */
@ApiStatus.Internal
final class BbAnimationLoader {
    /** Blockbench 允许把某轴缩放动画到 0，纯 0 会让矩阵退化，钳到它自己用的极小值。 */
    private static final float MIN_SCALE = 1.0E-5F;
    /** 贝塞尔段内部采样数（不含两端关键帧）。 */
    private static final int BEZIER_STEPS = 24;
    /** 子采样与段两端至少保留的时间间隔，避免时间轴上出现零宽段。 */
    private static final float TIME_EPS = 1.0E-5F;

    /** 装载结果；{@link #skeleton()} 为 {@code null} 表示这份工程没有可用动画。 */
    record Result(@Nullable Skeleton skeleton, Map<String, AnimationClip> clips, Set<String> directElements) {
        static final Result EMPTY = new Result(null, Map.of(), Set.of());

        boolean isEmpty() {
            return this.skeleton == null;
        }
    }

    private BbAnimationLoader() {
    }

    // ------------------------------------------------------------------
    // 入口
    // ------------------------------------------------------------------

    /**
     * @param elementIndex 元素 {@code uuid -> 元素 JSON}，用于把「直接挂在元素上的动画」变成骨骼
     */
    static Result load(JsonObject root, Hierarchy hierarchy, Map<String, JsonObject> elementIndex, ObjParseOptions options) {
        JsonArray animations = arrayOrNull(root, "animations");
        boolean mirror = options.convertToMinecraftSpace();
        float unit = options.scale();

        List<AnimSource> sources = new ArrayList<>();
        Set<String> directElements = new LinkedHashSet<>();
        Map<String, GroupBind> binds = new LinkedHashMap<>();
        if (animations != null && !animations.isEmpty()) {
            collectSources(animations, hierarchy, elementIndex, sources, directElements, binds);
        }
        // 即使没有内嵌剪辑，也从 groups[] 建骨架并记下原点锚点，供外部自定义 JSON 嫁接；
        // clips 为空时 hasAnimation() 仍为 false（与 geo 一致）。
        Skeleton skeleton = buildSkeleton(hierarchy, binds, directElements, options, mirror, unit);
        if (skeleton == null) {
            return Result.EMPTY;
        }
        Map<String, AnimationClip> clips = new LinkedHashMap<>();
        for (AnimSource source : sources) {
            AnimationClip clip = buildClip(source, binds, mirror, unit);
            if (clip != null) {
                registerClip(clips, clip);
            }
        }
        if (clips.isEmpty() && (animations == null || animations.isEmpty())) {
            ObjLog.debug("bbmodel 无 animations[]，仅导出分组骨架供外部动画使用");
        } else if (clips.isEmpty()) {
            ObjLog.debug("bbmodel 的 animations[] 里没有可用关键帧，仅保留分组骨架");
        }
        return new Result(skeleton, clips, directElements);
    }

    /** 一条动画在文件里的原始形态：动画对象 + 若干 animator 目标。 */
    private static final class AnimSource {
        final JsonObject json;
        final List<TargetSource> targets = new ArrayList<>();
        /** Blockbench effects animator（uuid/name/type 为 effects），不含骨骼轨道。 */
        final List<JsonObject> effectAnimators = new ArrayList<>();

        AnimSource(JsonObject json) {
            this.json = json;
        }
    }

    /** animator 目标（uuid 指向分组或元素）在文件里的原始形态。 */
    private static final class TargetSource {
        final String uuid;
        final JsonObject json;
        String bone;

        TargetSource(String uuid, JsonObject json) {
            this.uuid = uuid;
            this.json = json;
        }
    }

    /** 目标的绑定变换（分组或元素自带的那一层）；数组字段可能缺失，用访问器补默认值。 */
    private static final class GroupBind {
        static final GroupBind IDENTITY = new GroupBind(null, null, null, null, ObjMath.ORDER_ZYX);

        final float[] origin;
        final float[] rotation;
        final float[] translate;
        final float[] scale;
        final String order;

        GroupBind(@Nullable float[] origin, @Nullable float[] rotation, @Nullable float[] translate,
                @Nullable float[] scale, String order) {
            this.origin = origin;
            this.rotation = rotation;
            this.translate = translate;
            this.scale = scale;
            this.order = order == null ? ObjMath.ORDER_ZYX : order;
        }

        static GroupBind of(@Nullable GroupTransform t) {
            return t == null ? IDENTITY : new GroupBind(t.origin(), t.rotation(), t.translate(), t.scale(), t.rotationOrder());
        }

        float origin(int axis) {
            return this.origin == null ? 0.0F : this.origin[axis];
        }

        float rotation(int axis) {
            return this.rotation == null ? 0.0F : this.rotation[axis];
        }

        float translate(int axis) {
            return this.translate == null ? 0.0F : this.translate[axis];
        }

        float scale(int axis) {
            return this.scale == null ? 1.0F : this.scale[axis];
        }
    }

    // ------------------------------------------------------------------
    // 第一趟：扫 animator，登记骨骼
    // ------------------------------------------------------------------

    private static boolean collectSources(
            JsonArray animations,
            Hierarchy hierarchy,
            Map<String, JsonObject> elementIndex,
            List<AnimSource> sources,
            Set<String> directElements,
            Map<String, GroupBind> binds
    ) {
        for (JsonElement animation : animations) {
            if (!animation.isJsonObject()) {
                continue;
            }
            JsonObject aj = animation.getAsJsonObject();
            JsonElement animators = aj.get("animators");
            if (animators == null || animators.isJsonNull()) {
                ObjLog.debug("动画 {} 没有 animators，跳过", text(aj, "name", "?"));
                continue;
            }
            AnimSource source = new AnimSource(aj);
            if (animators.isJsonArray()) {
                for (JsonElement target : animators.getAsJsonArray()) {
                    if (!target.isJsonObject()) {
                        continue;
                    }
                    JsonObject tj = target.getAsJsonObject();
                    String uuid = text(tj, "uuid", null);
                    if (uuid == null) {
                        // 少数导出把目标写成骨骼 / 分组名而不是 uuid
                        uuid = resolveByName(hierarchy, elementIndex, text(tj, "name", null));
                    }
                    if (uuid != null) {
                        source.targets.add(new TargetSource(uuid, tj));
                    }
                }
            } else if (animators.isJsonObject()) {
                for (Map.Entry<String, JsonElement> entry : animators.getAsJsonObject().entrySet()) {
                    if (entry.getValue().isJsonObject()) {
                        source.targets.add(new TargetSource(entry.getKey(), entry.getValue().getAsJsonObject()));
                    }
                }
            } else {
                continue;
            }
            // 先拆出 effects animator，再解析骨骼目标
            List<TargetSource> boneTargets = new ArrayList<>();
            for (TargetSource target : source.targets) {
                if (isEffectsAnimator(target.uuid, target.json)) {
                    if (!isEmptyKeyframes(target.json)) {
                        source.effectAnimators.add(target.json);
                    }
                } else {
                    boneTargets.add(target);
                }
            }
            source.targets.clear();
            source.targets.addAll(boneTargets);
            for (TargetSource target : source.targets) {
                GroupBind bind = binds.get(target.uuid);
                if (bind == null && !binds.containsKey(target.uuid)) {
                    target.bone = resolveBone(target.uuid, hierarchy, elementIndex, binds, directElements);
                } else {
                    target.bone = bind == null ? null : hierarchy.boneName(target.uuid);
                }
            }
            source.targets.removeIf(t -> t.bone == null || isEmptyKeyframes(t.json));
            if (!source.targets.isEmpty() || !source.effectAnimators.isEmpty()) {
                sources.add(source);
            }
        }
        return !sources.isEmpty();
    }

    private static boolean isEffectsAnimator(String uuid, JsonObject animator) {
        if (uuid != null && "effects".equalsIgnoreCase(uuid)) {
            return true;
        }
        String type = text(animator, "type", null);
        if (type != null && "effects".equalsIgnoreCase(type)) {
            return true;
        }
        String name = text(animator, "name", null);
        return name != null && "effects".equalsIgnoreCase(name);
    }

    @Nullable
    private static String resolveBone(
            String uuid,
            Hierarchy hierarchy,
            Map<String, JsonObject> elementIndex,
            Map<String, GroupBind> binds,
            Set<String> directElements
    ) {
        if (hierarchy.isGroup(uuid)) {
            binds.put(uuid, GroupBind.of(hierarchy.transform(uuid)));
            return hierarchy.boneName(uuid);
        }
        JsonObject element = elementIndex.get(uuid);
        if (element == null) {
            ObjLog.debug("动画目标 {} 既不是分组也不是元素，忽略该轨道", uuid);
            binds.put(uuid, null);
            return null;
        }
        binds.put(uuid, GroupBind.of(GroupTransform.of(element)));
        directElements.add(uuid);
        return hierarchy.registerBone(uuid, text(element, "name", ""));
    }

    @Nullable
    private static String resolveByName(Hierarchy hierarchy, Map<String, JsonObject> elementIndex, @Nullable String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        for (String uuid : hierarchy.orderedGroupUuids()) {
            if (name.equals(hierarchy.displayName(uuid))) {
                return uuid;
            }
        }
        for (Map.Entry<String, JsonObject> entry : elementIndex.entrySet()) {
            if (name.equals(text(entry.getValue(), "name", null))) {
                return entry.getKey();
            }
        }
        return null;
    }

    private static boolean isEmptyKeyframes(JsonObject animator) {
        JsonElement keys = animator.get("keyframes");
        if (keys == null || keys.isJsonNull()) {
            return true;
        }
        if (keys.isJsonArray()) {
            return keys.getAsJsonArray().isEmpty();
        }
        return keys.isJsonObject() && keys.getAsJsonObject().isEmpty();
    }

    // ------------------------------------------------------------------
    // 第二趟：骨架
    // ------------------------------------------------------------------

    @Nullable
    private static Skeleton buildSkeleton(
            Hierarchy hierarchy,
            Map<String, GroupBind> binds,
            Set<String> directElements,
            ObjParseOptions options,
            boolean mirror,
            float unit
    ) {
        try {
            Skeleton.Builder builder = Skeleton.builder();
            Set<String> added = new LinkedHashSet<>();
            // 合成根：承接 offset 共轭，同时保证「未绑骨分组」永远落在单位变换上（见类注释）
            String rootName = hierarchy.reserveRootBone();
            added.add(rootName);
            builder.boneQuat(rootName, null, toModelSpace(new Vector3f(options.offset()), mirror, unit),
                    new Quaternionf(), new Vector3f(1.0F, 1.0F, 1.0F), null);

            for (String uuid : hierarchy.orderedGroupUuids()) {
                String bone = hierarchy.boneName(uuid);
                if (bone == null || !added.add(bone)) {
                    continue;
                }
                String parent = hierarchy.parent(uuid);
                String parentBone = parent == null ? null : hierarchy.boneName(parent);
                // 父分组因outliner缺失而排不住时退回挂根，Skeleton.Builder 要求「先父后子」
                if (parentBone == null || !added.contains(parentBone)) {
                    parentBone = rootName;
                }
                addBone(builder, bone, parentBone, bindOf(binds, uuid, hierarchy), mirror, unit);
            }
            // 被动画直接引用的元素：父 = 最近祖先分组，局部 = 元素自身变换
            for (String uuid : directElements) {
                String bone = hierarchy.boneName(uuid);
                if (bone == null || !added.add(bone)) {
                    continue;
                }
                String parentBone = hierarchy.bone(uuid, Set.of());
                if (parentBone == null || !added.contains(parentBone)) {
                    parentBone = rootName;
                }
                addBone(builder, bone, parentBone, bindOf(binds, uuid, hierarchy), mirror, unit);
            }
            return builder.build();
        } catch (RuntimeException e) {
            ObjLog.warn("bbmodel 骨架构建失败，退回静态模型：{}", e.toString());
            return null;
        }
    }

    /**
     * 动画目标用 collectSources 登记的绑定；未被动画点到的分组仍取 {@link Hierarchy#transform}，
     * 把 origin 换算成烘焙空间锚点，避免外部剪辑绕世界原点转而拆开部件。
     */
    /** 动画目标：binds 里一定有登记（可为 null 表示忽略）。 */
    private static GroupBind bindOf(Map<String, GroupBind> binds, String uuid) {
        GroupBind bind = binds.get(uuid);
        return bind == null ? GroupBind.IDENTITY : bind;
    }

    private static GroupBind bindOf(Map<String, GroupBind> binds, String uuid, Hierarchy hierarchy) {
        if (binds.containsKey(uuid)) {
            GroupBind bind = binds.get(uuid);
            return bind == null ? GroupBind.IDENTITY : bind;
        }
        return GroupBind.of(hierarchy.transform(uuid));
    }

    private static void addBone(Skeleton.Builder builder, String name, @Nullable String parent, GroupBind bind,
            boolean mirror, float unit) {
        Vector3f pivot = toModelSpace(new Vector3f(bind.origin(0), bind.origin(1), bind.origin(2)), mirror, unit);
        Vector3f translation = toModelSpace(new Vector3f(bind.translate(0), bind.translate(1), bind.translate(2)), mirror, unit);
        Vector3f scale = new Vector3f(bind.scale(0), bind.scale(1), bind.scale(2));
        Quaternionf rotation = rotationOf(bind.rotation(0), bind.rotation(1), bind.rotation(2), bind.order, mirror);
        builder.boneQuat(name, parent, translation, rotation, scale, pivot);
    }

    /** 模型空间（像素）→ 烘焙后顶点所在空间。 */
    private static Vector3f toModelSpace(Vector3f pixel, boolean mirror, float unit) {
        float z = pixel.z * unit;
        return new Vector3f(pixel.x * unit, pixel.y * unit, mirror ? -z : z);
    }

    /**
     * {@code C·Euler(x,y,z)·C = Euler(-x,-y,z)}（{@code C = diag(1,1,-1)}）：X / Y 轴不随
     * 镜像变向，角度取反；Z 轴自身被翻向，与角度取反抵消，所以分量原样保留。
     * 与顶点侧的 {@code z -> -z} 烘焙是同一个共轭，两者不一致会让镜像模型的
     * 俯仰（X）与偏航（Z）反着转。
     */
    private static Quaternionf rotationOf(float x, float y, float z, String order, boolean mirror) {
        return ObjMath.eulerDegreesToQuaternion(mirror ? -x : x, mirror ? -y : y, z, order);
    }

    // ------------------------------------------------------------------
    // 第三趟：动画片段
    // ------------------------------------------------------------------

    @Nullable
    private static AnimationClip buildClip(AnimSource source, Map<String, GroupBind> binds, boolean mirror, float unit) {
        JsonObject json = source.json;
        String name = text(json, "name", null);
        if (name == null || name.isEmpty()) {
            name = text(json, "uuid", "animation");
        }
        float declared = Math.max(0.0F, safeFloat(json.get("length"), 0.0F));
        boolean loop = isLooping(json);
        float speed = floatOr(json, "speed", 1.0F);
        if (json.has("anim_time_update") && !json.get("anim_time_update").isJsonNull()
                && !text(json, "anim_time_update", "").isEmpty()) {
            ObjLog.debug("动画 {} 使用 anim_time_update（Molang 驱动时间），按固定时长播放", name);
        }

        List<BoneTrack> tracks = new ArrayList<>();
        float maxTime = 0.0F;
        for (TargetSource target : source.targets) {
            GroupBind bind = bindOf(binds, target.uuid);
            Map<String, List<RawKey>> byChannel = new LinkedHashMap<>();
            Set<String> ignoredChannels = new LinkedHashSet<>();
            readKeyframes(target.json.get("keyframes"), byChannel, ignoredChannels);
            // 逐关键帧只收集不打印，每个骨骼聚合成一条，避免刷屏
            if (!ignoredChannels.isEmpty()) {
                ObjLog.warn("动画骨骼 {} 的通道 {} 本库不支持，已忽略（该骨骼这部分动画不会生效）",
                        target.bone, ignoredChannels);
            }
            if (byChannel.isEmpty()) {
                continue;
            }
            if (bool(target.json, "rotation_global", false)) {
                ObjLog.debug("动画目标 {} 使用 rotation_global（全局空间旋转），按局部欧拉近似", target.bone);
            }
            if (target.json.has("quaternion_interpolation") && !target.json.get("quaternion_interpolation").isJsonNull()) {
                ObjLog.debug("动画目标 {} 声明了 quaternion_interpolation，Blockbench 实际仍按欧拉插值", target.bone);
            }
            String order = bind.order;
            VectorKey[] position = vectorTrack(byChannel.get("position"), bind, ChannelType.POSITION, mirror, unit);
            VectorKey[] scale = vectorTrack(byChannel.get("scale"), bind, ChannelType.SCALE, mirror, unit);
            RotationKey[] rotation = rotationTrack(byChannel.get("rotation"), bind, order, mirror);
            BoneTrack.VisibilityKey[] visibility = visibilityTrack(byChannel.get("visibility"));
            for (VectorKey key : position) {
                maxTime = Math.max(maxTime, key.time());
            }
            for (VectorKey key : scale) {
                maxTime = Math.max(maxTime, key.time());
            }
            for (RotationKey key : rotation) {
                maxTime = Math.max(maxTime, key.time());
            }
            for (BoneTrack.VisibilityKey key : visibility) {
                maxTime = Math.max(maxTime, key.time());
            }
            if (position.length == 0 && scale.length == 0 && rotation.length == 0 && visibility.length == 0) {
                continue;
            }
            tracks.add(new BoneTrack(target.bone, position, rotation, scale, visibility, order));
        }
        List<AnimationEvent> events = new ArrayList<>();
        try {
            for (JsonObject effectAnimator : source.effectAnimators) {
                AnimationEventParser.readBbEffectKeyframes(effectAnimator.get("keyframes"), events);
            }
            // 骨骼 animator 上误挂的 effect/particle/sound/timeline 通道
            for (TargetSource target : source.targets) {
                AnimationEventParser.readBbEffectKeyframes(target.json.get("keyframes"), events);
            }
            AnimationEventParser.sort(events);
        } catch (Exception ex) {
            ObjLog.warn("动画 {} 的特效/指令关键帧解析失败，已跳过：{}", name, ex.toString());
            events = List.of();
        }
        float eventMax = 0.0F;
        for (AnimationEvent event : events) {
            eventMax = Math.max(eventMax, event.time());
        }
        if (tracks.isEmpty() && events.isEmpty()) {
            return null;
        }
        float duration = Math.max(declared, Math.max(maxTime, eventMax));
        return new AnimationClip(name, duration > 0.0F ? duration : 0.05F, loop, speed, tracks, events);
    }

    private static boolean isLooping(JsonObject animation) {
        JsonElement loop = animation.get("loop");
        if (loop == null || loop.isJsonNull()) {
            return false;
        }
        if (loop.isJsonPrimitive() && loop.getAsJsonPrimitive().isBoolean()) {
            return loop.getAsBoolean();
        }
        String s = loop.getAsString().toLowerCase(Locale.ROOT);
        // Blockbench：true / "loop" 循环；"hold" 停在末帧；false / "once" 播一遍
        return s.isEmpty() || s.equals("true") || s.equals("loop");
    }

    private static void registerClip(Map<String, AnimationClip> clips, AnimationClip clip) {
        AnimationClip stored = clip;
        String base = clip.name();
        int suffix = 1;
        while (clips.containsKey(stored.name())) {
            stored = clip.withName(base + '#' + suffix++);
        }
        clips.put(stored.name(), stored);
        // 「animation.model.idle」同时用末段短名注册别名，方便 UI 与外部代码直接写 idle
        String name = stored.name();
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot < name.length() - 1) {
            clips.putIfAbsent(name.substring(dot + 1), stored);
        }
    }

    // ------------------------------------------------------------------
    // 关键帧读取
    // ------------------------------------------------------------------

    private enum ChannelType {
        POSITION,
        ROTATION,
        SCALE
    }

    /** 一个尚未换算成绝对值的关键帧（value 是相对绑定姿态的增量 / 乘子）。 */
    private static final class RawKey {
        float time;
        final float[] value = new float[3];
        BoneTrack.Interpolation interpolation = BoneTrack.Interpolation.LINEAR;
        boolean uniform;
        float[] leftTime;
        float[] leftValue;
        float[] rightTime;
        float[] rightValue;
        boolean hasBezier;
    }

    /** 采样点：时间 + 相对值（贝塞尔段展开后的中间点也用它）。 */
    private static final class Sample {
        final float time;
        final float[] value;
        final BoneTrack.Interpolation interpolation;

        Sample(float time, float[] value, BoneTrack.Interpolation interpolation) {
            this.time = time;
            this.value = value;
            this.interpolation = interpolation;
        }
    }

    private static void readKeyframes(@Nullable JsonElement raw, Map<String, List<RawKey>> out, Set<String> ignoredChannels) {
        if (raw == null || raw.isJsonNull()) {
            return;
        }
        if (raw.isJsonArray()) {
            for (JsonElement element : raw.getAsJsonArray()) {
                readKey(element, null, out, ignoredChannels);
            }
            return;
        }
        if (!raw.isJsonObject()) {
            return;
        }
        JsonObject object = raw.getAsJsonObject();
        // 形态 A：{"position": [...], "scale": [...]}（按通道分组的旧导出）
        boolean perChannel = false;
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            if (entry.getValue().isJsonArray()) {
                perChannel = true;
                break;
            }
        }
        if (perChannel) {
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                if (!entry.getValue().isJsonArray()) {
                    continue;
                }
                for (JsonElement element : entry.getValue().getAsJsonArray()) {
                    readKey(element, entry.getKey(), out, ignoredChannels);
                }
            }
            return;
        }
        // 形态 B：{"0": {channel, ...}, "1.5": {...}}（时间作键）
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            if (!entry.getValue().isJsonObject()) {
                continue;
            }
            JsonObject kf = entry.getValue().getAsJsonObject();
            if (!kf.has("time")) {
                try {
                    kf.addProperty("time", Float.parseFloat(entry.getKey()));
                } catch (NumberFormatException ignored) {
                    continue;
                }
            }
            readKey(kf, null, out, ignoredChannels);
        }
    }

    private static void readKey(@Nullable JsonElement element, @Nullable String channelHint,
            Map<String, List<RawKey>> out, Set<String> ignoredChannels) {
        if (element == null || !element.isJsonObject()) {
            return;
        }
        JsonObject kf = element.getAsJsonObject();
        String channel = text(kf, "channel", channelHint);
        if (channel == null) {
            return;
        }
        channel = channel.toLowerCase(Locale.ROOT);
        switch (channel) {
            case "position", "rotation", "scale", "visibility" -> {
                // 继续
            }
            case "effect", "effects", "particle", "particles", "sound", "sounds",
                 "timeline", "instruction", "instructions" -> {
                // 特效/指令由 AnimationEventParser 另行收集，不进骨骼轨道
                return;
            }
            default -> {
                ignoredChannels.add(channel);
                return;
            }
        }
        RawKey key = new RawKey();
        key.time = safeFloat(kf.get("time"), 0.0F);
        key.uniform = bool(kf, "uniform", false);
        key.interpolation = BoneTrack.Interpolation.parse(text(kf, "interpolation", null));
        JsonElement points = kf.get("data_points");
        if (points != null && points.isJsonArray() && !points.getAsJsonArray().isEmpty()) {
            // 多段 data_points 是网格逐顶点形变，本库只做刚体，取第一段
            JsonElement first = points.getAsJsonArray().get(0);
            if (first != null && first.isJsonObject()) {
                JsonObject dp = first.getAsJsonObject();
                key.value[0] = safeFloat(dp.get("x"), 0.0F);
                key.value[1] = safeFloat(dp.get("y"), 0.0F);
                key.value[2] = safeFloat(dp.get("z"), 0.0F);
                if (dp.has("w") && !dp.get("w").isJsonNull()) {
                    ObjLog.debug("旋转关键帧带 w 分量（四元数插值），按欧拉三元组近似");
                }
            }
        } else {
            // 兼容 value:[x,y,z] / {x,y,z} / 标量
            JsonElement value = kf.get("value");
            if (value != null && value.isJsonArray()) {
                JsonArray arr = value.getAsJsonArray();
                for (int i = 0; i < 3; i++) {
                    key.value[i] = i < arr.size() ? safeFloat(arr.get(i), 0.0F) : 0.0F;
                }
            } else if (value != null && value.isJsonObject()) {
                JsonObject o = value.getAsJsonObject();
                key.value[0] = safeFloat(o.get("x"), 0.0F);
                key.value[1] = safeFloat(o.get("y"), 0.0F);
                key.value[2] = safeFloat(o.get("z"), 0.0F);
            } else if (value != null && value.isJsonPrimitive()) {
                key.value[0] = key.value[1] = key.value[2] = safeFloat(value, 0.0F);
            }
        }
        if (key.interpolation == BoneTrack.Interpolation.BEZIER) {
            key.leftTime = handle(kf, "bezier_left_time");
            key.leftValue = handle(kf, "bezier_left_value");
            key.rightTime = handle(kf, "bezier_right_time");
            key.rightValue = handle(kf, "bezier_right_value");
            key.hasBezier = key.leftValue != null || key.rightValue != null;
        }
        out.computeIfAbsent(channel, k -> new ArrayList<>()).add(key);
    }

    /** 句柄可以是标量、单元素数组或三元数组。 */
    @Nullable
    private static float[] handle(JsonObject kf, String key) {
        JsonElement element = kf.get(key);
        if (element == null || element.isJsonNull()) {
            return null;
        }
        float[] out = new float[3];
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            if (array.isEmpty()) {
                return null;
            }
            if (array.size() == 1) {
                out[0] = out[1] = out[2] = safeFloat(array.get(0), 0.0F);
            } else {
                for (int i = 0; i < 3; i++) {
                    out[i] = i < array.size() ? safeFloat(array.get(i), 0.0F) : 0.0F;
                }
            }
        } else if (element.isJsonPrimitive()) {
            out[0] = out[1] = out[2] = safeFloat(element, 0.0F);
        } else {
            return null;
        }
        return out;
    }

    /**
     * 排序 + 展开：把 {@code bezier} 段换成密集 {@code LINEAR} 子采样，
     * {@code catmullrom} / {@code step} 原样保留（真正的求值在 {@link BoneTrack} 里做）。
     */
    private static List<Sample> expand(List<RawKey> keys) {
        List<RawKey> sorted = new ArrayList<>(keys);
        sorted.sort((a, b) -> Float.compare(a.time, b.time));
        List<Sample> out = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            RawKey a = sorted.get(i);
            RawKey b = i + 1 < sorted.size() ? sorted.get(i + 1) : null;
            BoneTrack.Interpolation interp = a.interpolation;
            if (b == null) {
                interp = BoneTrack.Interpolation.LINEAR;
            } else if (interp == BoneTrack.Interpolation.BEZIER && !a.hasBezier) {
                interp = BoneTrack.Interpolation.LINEAR;
            }
            float[] value = a.uniform ? new float[]{a.value[0], a.value[0], a.value[0]} : a.value.clone();
            out.add(new Sample(a.time, value, interp == BoneTrack.Interpolation.BEZIER
                    ? BoneTrack.Interpolation.LINEAR : interp));
            if (b != null && interp == BoneTrack.Interpolation.BEZIER) {
                appendBezier(out, a, b);
            }
        }
        return out;
    }

    /**
     * 每轴一条 {@code (time, value)} 三次贝塞尔；Blockbench 的句柄按轴独立，
     * 时间轴取三轴句柄的代表值，保证同一采样点三轴共用一个时间。
     */
    private static void appendBezier(List<Sample> out, RawKey a, RawKey b) {
        float x0 = a.time;
        float x3 = b.time;
        float x1 = x0 + mean(a.rightTime);
        float x2 = x3 + mean(b.leftTime);
        float last = x0;
        for (int i = 1; i < BEZIER_STEPS; i++) {
            float u = (float) i / BEZIER_STEPS;
            float t = cubic(x0, x1, x2, x3, u);
            if (!(t > last + TIME_EPS) || !(t < x3 - TIME_EPS)) {
                continue;
            }
            float[] value = new float[3];
            boolean ok = true;
            for (int axis = 0; axis < 3; axis++) {
                float va = a.uniform ? a.value[0] : a.value[axis];
                float vb = a.uniform ? b.value[0] : b.value[axis];
                float ha = a.rightValue == null ? 0.0F : a.rightValue[axis];
                float hb = b.leftValue == null ? 0.0F : b.leftValue[axis];
                float v = cubic(va, va + ha, vb + hb, vb, u);
                value[axis] = v;
                ok &= Float.isFinite(v);
            }
            if (!ok) {
                continue;
            }
            out.add(new Sample(t, value, BoneTrack.Interpolation.LINEAR));
            last = t;
        }
    }

    private static float mean(@Nullable float[] v) {
        return v == null ? 0.0F : (v[0] + v[1] + v[2]) / 3.0F;
    }

    private static float cubic(float p0, float p1, float p2, float p3, float u) {
        float m = 1.0F - u;
        return m * m * m * p0 + 3.0F * m * m * u * p1 + 3.0F * m * u * u * p2 + u * u * u * p3;
    }

    /** 相对值 → 骨架要的绝对值（三条通道都是仿射 / 乘性映射，因此可与插值交换次序）。 */
    private static float absolute(GroupBind bind, ChannelType type, int axis, float relative) {
        return switch (type) {
            case POSITION -> bind.translate(axis) + relative;
            case ROTATION -> bind.rotation(axis) + relative;
            case SCALE -> {
                float factor = relative == 0.0F ? MIN_SCALE : relative;
                float value = bind.scale(axis) * factor;
                yield value == 0.0F ? MIN_SCALE : value;
            }
        };
    }

    /**
     * Blockbench {@code visibility} 通道：data_points 的 x（或标量）&gt; 0.5 为可见。
     * 缺省按 STEP 阶跃，与 Blockbench 时间轴开关一致。
     */
    private static BoneTrack.VisibilityKey[] visibilityTrack(@Nullable List<RawKey> raw) {
        if (raw == null || raw.isEmpty()) {
            return new BoneTrack.VisibilityKey[0];
        }
        List<Sample> samples = expand(raw);
        List<BoneTrack.VisibilityKey> out = new ArrayList<>(samples.size());
        for (Sample s : samples) {
            float v = s.value[0];
            boolean visible = v > 0.5F;
            BoneTrack.Interpolation interp = s.interpolation == BoneTrack.Interpolation.LINEAR
                    ? BoneTrack.Interpolation.LINEAR
                    : BoneTrack.Interpolation.STEP;
            out.add(new BoneTrack.VisibilityKey(s.time, visible, interp));
        }
        return out.toArray(new BoneTrack.VisibilityKey[0]);
    }

    private static VectorKey[] vectorTrack(
            @Nullable List<RawKey> raw,
            GroupBind bind,
            ChannelType type,
            boolean mirror,
            float unit
    ) {
        if (raw == null || raw.isEmpty()) {
            return new VectorKey[0];
        }
        List<Sample> samples = expand(raw);
        List<VectorKey> out = new ArrayList<>(samples.size());
        for (Sample sample : samples) {
            float x = absolute(bind, type, 0, sample.value[0]);
            float y = absolute(bind, type, 1, sample.value[1]);
            float z = absolute(bind, type, 2, sample.value[2]);
            Vector3f v = type == ChannelType.POSITION
                    ? toModelSpace(new Vector3f(x, y, z), mirror, unit)
                    : new Vector3f(x, y, z);
            out.add(new VectorKey(sample.time, v, sample.interpolation));
        }
        return out.toArray(new VectorKey[0]);
    }

    private static RotationKey[] rotationTrack(@Nullable List<RawKey> raw, GroupBind bind, String order, boolean mirror) {
        if (raw == null || raw.isEmpty()) {
            return new RotationKey[0];
        }
        List<Sample> samples = expand(raw);
        List<RotationKey> out = new ArrayList<>(samples.size());
        for (Sample sample : samples) {
            float x = absolute(bind, ChannelType.ROTATION, 0, sample.value[0]);
            float y = absolute(bind, ChannelType.ROTATION, 1, sample.value[1]);
            float z = absolute(bind, ChannelType.ROTATION, 2, sample.value[2]);
            float mx = mirror ? -x : x;
            float my = mirror ? -y : y;
            Quaternionf q = ObjMath.eulerDegreesToQuaternion(mx, my, z, order);
            // 欧拉绝对值一并存进关键帧：BoneTrack 会按分量插值，与 Blockbench 行为一致
            out.add(new RotationKey(sample.time, q, sample.interpolation, new Vector3f(mx, my, z)));
        }
        return out.toArray(new RotationKey[0]);
    }
}
