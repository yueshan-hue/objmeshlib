package net.objmeshlib.internal.anim;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.anim.AnimationClip;
import net.objmeshlib.api.anim.AnimationEvent;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.BoneTrack;
import net.objmeshlib.api.anim.Skeleton;
import net.objmeshlib.internal.bb.ModelSpace;
import net.objmeshlib.api.math.ObjMath;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * GeckoLib / Bedrock {@code .animation.json} 的加载器（内部实现）。
 *
 * <p>与 {@link AnimationJsonLoader}（本库自定义格式，文件里自带 {@code skeleton}）的关键区别：
 * GeckoLib 把骨架放在 {@code .geo.json} 的 {@code bones[]} 里，动画文件<b>只有关键帧</b>。
 * 因此本类不自己建骨架，而是由调用方把几何侧解析出的 {@link Skeleton} 传进来，
 * 组合成完整的 {@link AnimationResource}。
 *
 * <h2>识别的字段</h2>
 * <pre>{@code
 * {
 *   "format_version": "1.8.0",
 *   "animations": {
 *     "animation.model.walk": {
 *       "loop": true | false | "hold_on_last_frame",
 *       "animation_length": 2.0,          // 秒；旧件写 "length"
 *       "bones": {
 *         "head": {
 *           "rotation": { "0.0": [0,0,0], "1.5": [45,0,0] },   // 键是秒数字符串
 *           "position": [0, 1, 0],                             // 无关键帧 = 全程常量
 *           "scale":    { "0.0": {"vector":[1,1,1], "lerp": true} }
 *         }
 *       }
 *     }
 *   }
 * }
 * }</pre>
 *
 * <p>关键帧值支持三形态：数组 {@code [x,y,z]}、对象 {@code {"0":x,"1":y,"2":z}}、
 * 单值（按 {@code vector} 取，或当作三轴同值）。
 * 注意「时间→值」表与「三轴对象」在键上会撞车（都可能写 0/1/2），本类把
 * <b>恰好三个且依次为 0、1、2 的键</b>判成三轴向量，其余全数字键一律按时间表处理（Bedrock 语义）。
 *
 * <h2>插值与表达式</h2>
 * {@code lerp_mode: "catmullrom"} 映射到 {@link BoneTrack.Interpolation#CATMULL_ROM}；
 * {@code "lerp": false} / {@code lerp_mode: "bezier"} 的贝塞尔段在装载期按句柄烘焙成密集
 * {@link BoneTrack.Interpolation#LINEAR} 子关键帧（与 Blockbench 通路同构，24 步）；
 * {@code pre}+{@code post} 同时存在时按 GeckoLib 语义拆成 {@code t-ε} / {@code t} 两帧。
 * 通道 {@code visibility} 解析为 {@link BoneTrack.VisibilityKey}（仅有显隐时仍保留轨道）。
 * 通道值里的 Molang（{@code math.*} / {@code query.anim_time} 子集）按动画时长密采样烘焙。
 * {@code particle_effects} / {@code sound_effects} / {@code timeline} / {@code effects} 等通道解析为 {@link net.objmeshlib.api.anim.AnimationEvent}；{@code bone_order} 仍不解析。
 * 旋转通道按 {@link #GEO_ROTATION_ORDER}（ZYX）解旋，且角度分量取 {@code (-x, +y, -z)}，
 * 与 {@code GeoJsonParser#geoRotation} 烘焙绑定姿态用的是同一套约定（两者均由
 * {@code .ref/probe/BoneSpaceProbe} 对真实 GeckoLib jar 定案），故绑定与动画自洽；
 * {@code position} / {@code scale} 通道保持原样取值（镜像共轭会自动把 X 平移取反）。
 * 仍<b>必须用真实导出件在游戏内比对验收</b>。
 */
@ApiStatus.Internal
public final class GeoAnimationLoader {
    /**
     * geo 动画旋转的轴序，与 {@code GeoJsonParser} 绑定烘焙保持一致：Blockbench 与 GeckoLib
     * 都以 ZYX 解旋（{@code BakedAnimationsAdapter} 把曲线交给 {@code rotationZYX}）。
     */
    private static final String GEO_ROTATION_ORDER = ObjMath.ORDER_ZYX;

    private final ResourceManager manager;

    public GeoAnimationLoader(ResourceManager manager) {
        this.manager = manager;
    }

    /**
     * 读取动画文件并把剪辑挂到给定骨架上。
     *
     * @param skeleton 来自配对几何（{@code .geo.json}）的骨架；{@code null} 表示几何没提供骨架
     * @return 解析结果；文件缺失返回 {@code null}
     */
    @Nullable
    public AnimationResource load(ResourceLocation id, @Nullable Skeleton skeleton) throws IOException {
        if (skeleton == null) {
            ObjLog.warn("动画 {} 找不到配对几何的骨架，无法绑定（请确认模型已注册且含 bones[]）", id);
            return null;
        }
        Optional<Resource> optional = manager.getResource(id);
        if (optional.isEmpty()) {
            return null;
        }
        JsonObject root;
        try (var reader = new InputStreamReader(optional.get().open(), StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (!parsed.isJsonObject()) {
                throw new ObjParseException("动画 JSON 顶层不是对象", id);
            }
            root = parsed.getAsJsonObject();
        } catch (JsonParseException e) {
            throw new ObjParseException("动画 JSON 不是合法 JSON", id, e);
        }

        JsonObject animations = objectOrNull(root, "animations");
        if (animations == null || animations.isEmpty()) {
            ObjLog.warn("动画 {} 没有 animations 对象", id);
            return new AnimationResource(id, skeleton, Map.of());
        }
        Map<String, AnimationClip> clips = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : animations.entrySet()) {
            if (!entry.getValue().isJsonObject()) {
                continue;
            }
            AnimationClip clip = readClip(entry.getKey(), entry.getValue().getAsJsonObject(), id, skeleton, ModelSpace.recalled(skeleton));
            if (clip == null) {
                continue;
            }
            putBoth(clips, clip.name(), clip);
        }
        if (clips.isEmpty()) {
            ObjLog.warn("动画 {} 里没有任何可用剪辑", id);
        }
        return new AnimationResource(id, skeleton, clips);
    }

    /**
     * 从已解析的 JSON 根对象装载（供测试与内存资源）；语义同 {@link #load(ResourceLocation, Skeleton)}。
     */
    @Nullable
    public AnimationResource load(ResourceLocation id, JsonElement root, @Nullable Skeleton skeleton) {
        if (skeleton == null) {
            ObjLog.warn("动画 {} 找不到配对几何的骨架，无法绑定（请确认模型已注册且含 bones[]）", id);
            return null;
        }
        if (root == null || !root.isJsonObject()) {
            throw new ObjParseException("动画 JSON 顶层不是对象", id);
        }
        JsonObject animations = objectOrNull(root.getAsJsonObject(), "animations");
        if (animations == null || animations.isEmpty()) {
            ObjLog.warn("动画 {} 没有 animations 对象", id);
            return new AnimationResource(id, skeleton, Map.of());
        }
        Map<String, AnimationClip> clips = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : animations.entrySet()) {
            if (!entry.getValue().isJsonObject()) {
                continue;
            }
            AnimationClip clip = readClip(entry.getKey(), entry.getValue().getAsJsonObject(), id, skeleton, ModelSpace.recalled(skeleton));
            if (clip == null) {
                continue;
            }
            putBoth(clips, clip.name(), clip);
        }
        if (clips.isEmpty()) {
            ObjLog.warn("动画 {} 里没有任何可用剪辑", id);
        }
        return new AnimationResource(id, skeleton, clips);
    }

    /**
     * 同时以「全名」和「去掉 {@code animation.<对象>.} 前缀的短名」登记，
     * 让使用方 {@code play("walk")} 与 {@code play("animation.model.walk")} 都能命中；
     * 任一形式已被占用时不覆盖，避免短名撞车静默改语义。
     */
    private static void putBoth(Map<String, AnimationClip> clips, String name, AnimationClip clip) {
        clips.putIfAbsent(name, clip);
        String shortName = shortName(name);
        if (shortName != null) {
            clips.putIfAbsent(shortName, clip);
        }
    }

    @Nullable
    private static String shortName(String full) {
        // animation.<对象>.<剪辑> → <剪辑>；段数不足就保持原样
        String[] parts = full.split("\\.");
        return parts.length >= 3 ? parts[parts.length - 1] : null;
    }

    @Nullable
    private AnimationClip readClip(String name, JsonObject anim, ResourceLocation source, Skeleton skeleton, @Nullable ModelSpace.Space space) {
        float duration = floatOr(anim, "animation_length", floatOr(anim, "length", 0.0F));
        boolean loop = boolLoop(anim.get("loop"));

        JsonObject bones = objectOrNull(anim, "bones");
        List<BoneTrack> tracks = new ArrayList<>();
        Notes notes = new Notes();
        if (bones != null) {
            for (Map.Entry<String, JsonElement> boneEntry : bones.entrySet()) {
                if (!boneEntry.getValue().isJsonObject()) {
                    continue;
                }
                String bone = boneEntry.getKey();
                if (!skeleton.hasBone(bone)) {
                    // 骨架来自几何的 bones[]，对不上说明两份资源不同源；留到汇总里一次性告警
                    notes.unknownBones.add(bone);
                    continue;
                }
                BoneTrack track = readTrack(bone, boneEntry.getValue().getAsJsonObject(), notes, duration, space);
                if (track != null && track.keyCount() > 0) {
                    tracks.add(track);
                    duration = Math.max(duration, track.endTime());
                }
            }
        }
        // 降级全部按骨骼聚合，一个文件一个骨骼只说一次，不隔关键帧刷屏
        if (!notes.unknownBones.isEmpty()) {
            ObjLog.warn("动画 {} 的骨骼 {} 在配对几何里不存在，这些轨道已忽略", source, notes.unknownBones);
        }
        if (!notes.bezierBones.isEmpty()) {
            ObjLog.debug("动画 {} 的骨骼 {} 含贝塞尔关键帧，已烘焙为密集线性子帧", source, notes.bezierBones);
        }
        if (!notes.molangBones.isEmpty()) {
            ObjLog.debug("动画 {} 的骨骼 {} 含 Molang 通道值，已按 anim_time 密采样烘焙", source, notes.molangBones);
        }
        if (!notes.handleBones.isEmpty()) {
            ObjLog.debug("动画 {} 的骨骼 {} 同时写了 pre / post，已按 GeckoLib 语义拆成双关键帧", source, notes.handleBones);
        }
        if (!notes.molangFailed.isEmpty()) {
            ObjLog.warn("动画 {} 的骨骼 {} 有无法求值的 Molang，相关分量按 0 处理", source, notes.molangFailed);
        }
        if (tracks.isEmpty()) {
            return null;
        }
        // 没声明时长又拿不到关键帧时间时，兜 1 秒：0 时长会让插值除零
        float safeDuration = duration > 0.0F ? duration : 1.0F;
        List<AnimationEvent> events = new ArrayList<>();
        try {
            AnimationEventParser.readBedrockChannels(anim, events);
            AnimationEventParser.sort(events);
        } catch (Exception ex) {
            ObjLog.warn("动画 {} 的特效/指令通道解析失败，已跳过：{}", source, ex.toString());
            events = List.of();
        }
        float eventMax = 0.0F;
        for (AnimationEvent event : events) {
            eventMax = Math.max(eventMax, event.time());
        }
        float withEvents = Math.max(safeDuration, eventMax);
        return new AnimationClip(name, withEvents > 0.0F ? withEvents : 0.05F, loop, 1.0F, tracks, events);
    }

    /** {@code loop} 允许布尔，也允许 GeckoLib 的字符串枚举。 */
    private static boolean boolLoop(@Nullable JsonElement raw) {
        if (raw == null || raw.isJsonNull()) {
            return false;
        }
        if (raw.isJsonPrimitive()) {
            JsonPrimitive primitive = raw.getAsJsonPrimitive();
            if (primitive.isBoolean()) {
                return primitive.getAsBoolean();
            }
            String s = primitive.getAsString().toLowerCase(Locale.ROOT);
            // "hold_on_last_frame" 语义是「播完定格」而非循环，只有显式 true / loop 才循环
            return s.equals("true") || s.equals("loop");
        }
        return false;
    }

    /** 逐骨骼的降级记录；一个剪辑解完按集合汇总告警，避免逐关键帧刷屏。 */
    private static final class Notes {
        final Set<String> unknownBones = new LinkedHashSet<>();
        final Set<String> bezierBones = new LinkedHashSet<>();
        final Set<String> molangBones = new LinkedHashSet<>();
        final Set<String> handleBones = new LinkedHashSet<>();
        final Set<String> molangFailed = new LinkedHashSet<>();
    }

    private static final int BEZIER_STEPS = 24;
    private static final float BEZIER_TIME_EPS = 1.0E-4F;
    private static final float PRE_POST_EPS = 0.001F;
    /** Molang 通道密采样频率（Hz）。 */
    private static final float MOLANG_SAMPLE_HZ = 20.0F;

    @Nullable
    private BoneTrack readTrack(String bone, JsonObject channels, Notes notes, float clipDurationHint, @Nullable ModelSpace.Space space) {
        List<BoneTrack.VectorKey> position = readVectorKeys(channels.get("position"), bone, notes, clipDurationHint);
        // geo position 与 pivot 一样以文件单位（像素）书写；顶点已乘解析 scale，位移必须同样换算。
        if (space != null && !space.identityDelta()) {
            List<BoneTrack.VectorKey> scaled = new ArrayList<>(position.size());
            for (BoneTrack.VectorKey key : position) {
                scaled.add(new BoneTrack.VectorKey(key.time(), space.delta(key.value()), key.interpolation()));
            }
            position = scaled;
        } else if (space != null && space.mirrorZ()) {
            List<BoneTrack.VectorKey> scaled = new ArrayList<>(position.size());
            for (BoneTrack.VectorKey key : position) {
                scaled.add(new BoneTrack.VectorKey(key.time(), space.delta(key.value()), key.interpolation()));
            }
            position = scaled;
        }
        List<BoneTrack.RotationKey> rotation = readRotationKeys(channels.get("rotation"), bone, notes, clipDurationHint);
        if (space != null && space.mirrorZ()) {
            List<BoneTrack.RotationKey> mirrored = new ArrayList<>(rotation.size());
            for (BoneTrack.RotationKey key : rotation) {
                Vector3f euler = key.eulerDegrees() == null ? null : new Vector3f(-key.eulerDegrees().x, -key.eulerDegrees().y, key.eulerDegrees().z);
                Quaternionf q = euler == null
                        ? ModelSpace.mirrorRotation(key.value())
                        : ObjMath.eulerDegreesToQuaternion(euler.x, euler.y, euler.z, GEO_ROTATION_ORDER);
                mirrored.add(new BoneTrack.RotationKey(key.time(), q, key.interpolation(), euler));
            }
            rotation = mirrored;
        }
        List<BoneTrack.VectorKey> scale = readVectorKeys(channels.get("scale"), bone, notes, clipDurationHint);
        BoneTrack.VisibilityKey[] visibility = readVisibilityKeys(channels.get("visibility"), bone, notes);
        if (position.isEmpty() && rotation.isEmpty() && scale.isEmpty() && visibility.length == 0) {
            return null;
        }
        return new BoneTrack(bone,
                position.toArray(new BoneTrack.VectorKey[0]),
                rotation.toArray(new BoneTrack.RotationKey[0]),
                scale.toArray(new BoneTrack.VectorKey[0]),
                visibility,
                GEO_ROTATION_ORDER);
    }

    /**
     * Bedrock / Blockbench {@code visibility} channel: first component (or scalar) &gt; 0.5 means visible.
     * Default STEP. Visibility-only tracks are kept.
     */
    private static BoneTrack.VisibilityKey[] readVisibilityKeys(
            @Nullable JsonElement raw, String bone, Notes notes) {
        List<Keyframe> rawKeys = readKeyframes(raw, bone, notes);
        if (rawKeys.isEmpty()) {
            return new BoneTrack.VisibilityKey[0];
        }
        List<BoneTrack.VisibilityKey> out = new ArrayList<>(rawKeys.size());
        for (Keyframe kf : rawKeys) {
            float v;
            if (kf.expr[0] != null) {
                Float ev = MolangEval.tryEval(kf.expr[0], kf.time);
                if (ev == null) {
                    notes.molangFailed.add(bone);
                    v = 1.0F;
                } else {
                    notes.molangBones.add(bone);
                    v = ev;
                }
            } else {
                v = Float.isNaN(kf.xyz[0]) ? 1.0F : kf.xyz[0];
            }
            BoneTrack.Interpolation interp = kf.interpolation == BoneTrack.Interpolation.LINEAR
                    ? BoneTrack.Interpolation.LINEAR
                    : BoneTrack.Interpolation.STEP;
            out.add(new BoneTrack.VisibilityKey(kf.time, v > 0.5F, interp));
        }
        out.sort(Comparator.comparingDouble(BoneTrack.VisibilityKey::time));
        return out.toArray(new BoneTrack.VisibilityKey[0]);
    }

    private static List<BoneTrack.VectorKey> readVectorKeys(
            @Nullable JsonElement raw, String bone, Notes notes, float clipDurationHint) {
        List<Keyframe> rawKeys = readKeyframes(raw, bone, notes);
        rawKeys = expandBezier(rawKeys, bone, notes);
        boolean anyMolang = false;
        for (Keyframe kf : rawKeys) {
            if (kf.hasMolang()) {
                anyMolang = true;
                notes.molangBones.add(bone);
            }
        }
        if (anyMolang) {
            rawKeys = bakeMolang(rawKeys, bone, notes, clipDurationHint);
        }
        List<BoneTrack.VectorKey> out = new ArrayList<>();
        for (Keyframe kf : rawKeys) {
            Vector3f v = valueNumeric(kf, bone, notes);
            if (v == null) {
                continue;
            }
            out.add(new BoneTrack.VectorKey(kf.time, v, kf.interpolation));
        }
        out.sort(Comparator.comparingDouble(BoneTrack.VectorKey::time));
        return out;
    }

    private static List<BoneTrack.RotationKey> readRotationKeys(
            @Nullable JsonElement raw, String bone, Notes notes, float clipDurationHint) {
        List<Keyframe> rawKeys = readKeyframes(raw, bone, notes);
        rawKeys = expandBezier(rawKeys, bone, notes);
        boolean anyMolang = false;
        for (Keyframe kf : rawKeys) {
            if (kf.hasMolang()) {
                anyMolang = true;
                notes.molangBones.add(bone);
            }
        }
        if (anyMolang) {
            rawKeys = bakeMolang(rawKeys, bone, notes, clipDurationHint);
        }
        List<BoneTrack.RotationKey> out = new ArrayList<>();
        for (Keyframe kf : rawKeys) {
            Vector3f euler = valueNumeric(kf, bone, notes);
            if (euler == null) {
                continue;
            }
            Vector3f signed = new Vector3f(-euler.x, euler.y, -euler.z);
            Quaternionf q = ObjMath.eulerDegreesToQuaternion(signed.x, signed.y, signed.z, GEO_ROTATION_ORDER);
            out.add(new BoneTrack.RotationKey(kf.time, q, kf.interpolation, signed));
        }
        out.sort(Comparator.comparingDouble(BoneTrack.RotationKey::time));
        return out;
    }

    /** 装载期中间关键帧：数值或 Molang 分量 + 可选贝塞尔左右句柄。 */
    private static final class Keyframe {
        float time;
        /** 已解析的数值；某轴若是表达式则为 NaN。 */
        final float[] xyz = new float[]{0, 0, 0};
        /** 非空表示该轴是 Molang 表达式。 */
        final String[] expr = new String[3];
        BoneTrack.Interpolation interpolation = BoneTrack.Interpolation.LINEAR;
        /** 相对值句柄（右/左），绝对控制点 = 本帧值 + 句柄。 */
        @Nullable float[] rightHandle;
        @Nullable float[] leftHandle;
        boolean hasMolang() {
            return expr[0] != null || expr[1] != null || expr[2] != null;
        }
    }

    private static List<Keyframe> readKeyframes(@Nullable JsonElement raw, String bone, Notes notes) {
        List<Keyframe> out = new ArrayList<>();
        if (raw == null || raw.isJsonNull()) {
            return out;
        }
        if (raw.isJsonArray()) {
            JsonArray top = raw.getAsJsonArray();
            // 形态 A0：全程常量 [x,y,z] / [u]（可含 Molang 字符串）→ 时间 0 单关键帧
            if (!top.isEmpty() && !top.get(0).isJsonArray()) {
                Keyframe kf = new Keyframe();
                kf.time = 0.0F;
                fillFromElement(kf, top, bone, notes);
                kf.interpolation = BoneTrack.Interpolation.STEP;
                out.add(kf);
                return out;
            }
            // 形态 A1：[[t, x, y, z], ...]
            for (JsonElement e : top) {
                if (!e.isJsonArray()) {
                    continue;
                }
                JsonArray a = e.getAsJsonArray();
                if (a.size() < 4) {
                    continue;
                }
                Keyframe kf = new Keyframe();
                kf.time = number(a.get(0), 0.0F);
                fillAxes(kf, a.get(1), a.get(2), a.get(3));
                kf.interpolation = BoneTrack.Interpolation.LINEAR;
                out.add(kf);
            }
            out.sort(Comparator.comparingDouble(k -> k.time));
            return out;
        }
        if (!raw.isJsonObject()) {
            return out;
        }
        JsonObject object = raw.getAsJsonObject();
        if (looksLikeSingleValue(object)) {
            Keyframe kf = new Keyframe();
            kf.time = 0.0F;
            fillFromElement(kf, unwrapValue(object), bone, notes);
            kf.interpolation = BoneTrack.Interpolation.STEP;
            out.add(kf);
            return out;
        }
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            float time;
            try {
                time = Float.parseFloat(entry.getKey());
            } catch (NumberFormatException ignored) {
                continue;
            }
            appendBedrockKeyframes(out, time, entry.getValue(), bone, notes);
        }
        out.sort(Comparator.comparingDouble(k -> k.time));
        return out;
    }

    /**
     * Bedrock / GeckoLib：{@code pre}+{@code post} 拆成 {@code t-ε} 与 {@code t} 两帧；
     * {@code lerp:false} / {@code lerp_mode:bezier} 记为 {@link BoneTrack.Interpolation#BEZIER}。
     */
    private static void appendBedrockKeyframes(
            List<Keyframe> out, float time, JsonElement element, String bone, Notes notes) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (!element.isJsonObject()) {
            Keyframe kf = new Keyframe();
            kf.time = time;
            fillFromElement(kf, element, bone, notes);
            kf.interpolation = BoneTrack.Interpolation.LINEAR;
            out.add(kf);
            return;
        }
        JsonObject object = element.getAsJsonObject();
        BoneTrack.Interpolation interp = interpolationOf(object);
        boolean hasPre = object.has("pre") && !object.get("pre").isJsonNull();
        boolean hasPost = object.has("post") && !object.get("post").isJsonNull();
        if (hasPre && hasPost) {
            notes.handleBones.add(bone);
            if (interp == BoneTrack.Interpolation.BEZIER) {
                // 贝塞尔：单关键帧，post 为取值，pre 作左控点（相对偏移），交给 expandBezier 烘焙
                notes.bezierBones.add(bone);
                Keyframe post = new Keyframe();
                post.time = time;
                fillFromElement(post, object.get("post"), bone, notes);
                post.interpolation = BoneTrack.Interpolation.BEZIER;
                Keyframe preTmp = new Keyframe();
                fillFromElement(preTmp, object.get("pre"), bone, notes);
                post.leftHandle = new float[]{
                        preTmp.xyz[0] - post.xyz[0],
                        preTmp.xyz[1] - post.xyz[1],
                        preTmp.xyz[2] - post.xyz[2]
                };
                out.add(post);
                return;
            }
            // 非贝塞尔：GeckoLib 语义，pre 在 t-ε、post 在 t，形成尖点
            Keyframe pre = new Keyframe();
            pre.time = time <= 0.0F ? time : time - PRE_POST_EPS;
            fillFromElement(pre, object.get("pre"), bone, notes);
            pre.interpolation = BoneTrack.Interpolation.STEP;
            out.add(pre);
            Keyframe post = new Keyframe();
            post.time = time;
            fillFromElement(post, object.get("post"), bone, notes);
            post.interpolation = interp;
            out.add(post);
            return;
        }
        Keyframe kf = new Keyframe();
        kf.time = time;
        JsonElement valueEl = hasPost ? object.get("post")
                : hasPre ? object.get("pre")
                : object.has("vector") ? object.get("vector")
                : element;
        fillFromElement(kf, valueEl, bone, notes);
        kf.interpolation = interp;
        if (interp == BoneTrack.Interpolation.BEZIER) {
            notes.bezierBones.add(bone);
        }
        out.add(kf);
    }

    private static JsonElement unwrapValue(JsonObject object) {
        if (object.has("vector")) {
            return object.get("vector");
        }
        if (object.has("post")) {
            return object.get("post");
        }
        if (object.has("pre")) {
            return object.get("pre");
        }
        return object;
    }

    private static void fillFromElement(Keyframe kf, @Nullable JsonElement raw, String bone, Notes notes) {
        if (raw == null || raw.isJsonNull()) {
            return;
        }
        if (raw.isJsonArray()) {
            JsonArray a = raw.getAsJsonArray();
            if (a.size() == 1) {
                fillAxes(kf, a.get(0), a.get(0), a.get(0));
            } else if (a.size() >= 3) {
                fillAxes(kf, a.get(0), a.get(1), a.get(2));
            }
            return;
        }
        if (raw.isJsonObject()) {
            JsonObject o = raw.getAsJsonObject();
            fillAxes(kf, axisEl(o, "0", "x"), axisEl(o, "1", "y"), axisEl(o, "2", "z"));
            return;
        }
        if (raw.isJsonPrimitive()) {
            fillAxes(kf, raw, raw, raw);
        }
    }

    @Nullable
    private static JsonElement axisEl(JsonObject o, String indexKey, String nameKey) {
        if (o.has(indexKey)) {
            return o.get(indexKey);
        }
        return o.get(nameKey);
    }

    private static void fillAxes(Keyframe kf, @Nullable JsonElement x, @Nullable JsonElement y, @Nullable JsonElement z) {
        fillAxis(kf, 0, x);
        fillAxis(kf, 1, y);
        fillAxis(kf, 2, z);
    }

    private static void fillAxis(Keyframe kf, int axis, @Nullable JsonElement e) {
        if (e == null || e.isJsonNull()) {
            kf.xyz[axis] = 0.0F;
            return;
        }
        if (!e.isJsonPrimitive()) {
            kf.xyz[axis] = 0.0F;
            return;
        }
        JsonPrimitive p = e.getAsJsonPrimitive();
        if (p.isNumber()) {
            kf.xyz[axis] = p.getAsFloat();
            return;
        }
        String s = p.getAsString().trim();
        Float plain = MolangEval.tryPlainNumber(s);
        if (plain != null) {
            kf.xyz[axis] = plain;
            return;
        }
        kf.expr[axis] = s;
        kf.xyz[axis] = Float.NaN;
    }

    /** 把 BEZIER 段展开为密集 LINEAR 子采样。 */
    private static List<Keyframe> expandBezier(List<Keyframe> keys, String bone, Notes notes) {
        if (keys.size() < 2) {
            for (Keyframe kf : keys) {
                if (kf.interpolation == BoneTrack.Interpolation.BEZIER) {
                    kf.interpolation = BoneTrack.Interpolation.LINEAR;
                }
            }
            return keys;
        }
        List<Keyframe> sorted = new ArrayList<>(keys);
        sorted.sort(Comparator.comparingDouble(k -> k.time));
        List<Keyframe> out = new ArrayList<>(sorted.size() * 2);
        for (int i = 0; i < sorted.size(); i++) {
            Keyframe a = sorted.get(i);
            Keyframe b = i + 1 < sorted.size() ? sorted.get(i + 1) : null;
            BoneTrack.Interpolation interp = a.interpolation;
            Keyframe copy = copyKey(a);
            if (b == null || interp != BoneTrack.Interpolation.BEZIER) {
                if (copy.interpolation == BoneTrack.Interpolation.BEZIER) {
                    copy.interpolation = BoneTrack.Interpolation.LINEAR;
                }
                out.add(copy);
                continue;
            }
            notes.bezierBones.add(bone);
            copy.interpolation = BoneTrack.Interpolation.LINEAR;
            out.add(copy);
            appendBezierSamples(out, a, b);
        }
        return out;
    }

    private static void appendBezierSamples(List<Keyframe> out, Keyframe a, Keyframe b) {
        float x0 = a.time;
        float x3 = b.time;
        // 时间句柄：无显式时间偏移时在段内均匀取 u
        float last = x0;
        for (int i = 1; i < BEZIER_STEPS; i++) {
            float u = (float) i / BEZIER_STEPS;
            float t = x0 + (x3 - x0) * u;
            if (!(t > last + BEZIER_TIME_EPS) || !(t < x3 - BEZIER_TIME_EPS)) {
                continue;
            }
            Keyframe mid = new Keyframe();
            mid.time = t;
            mid.interpolation = BoneTrack.Interpolation.LINEAR;
            for (int axis = 0; axis < 3; axis++) {
                float va = a.xyz[axis];
                float vb = b.xyz[axis];
                // 若端点仍是表达式，先不在这里求；贝塞尔烘焙要求数值端点
                if (Float.isNaN(va)) {
                    va = 0.0F;
                }
                if (Float.isNaN(vb)) {
                    vb = 0.0F;
                }
                float ha = a.rightHandle == null ? 0.0F : a.rightHandle[axis];
                float hb = b.leftHandle == null ? 0.0F : b.leftHandle[axis];
                // 无句柄时退化为 smoothstep 型三次（P1=P0, P2=P3），仍异于线性
                mid.xyz[axis] = cubic(va, va + ha, vb + hb, vb, u);
            }
            out.add(mid);
            last = t;
        }
    }

    private static float cubic(float p0, float p1, float p2, float p3, float u) {
        float m = 1.0F - u;
        return m * m * m * p0 + 3.0F * m * m * u * p1 + 3.0F * m * u * u * p2 + u * u * u * p3;
    }

    private static Keyframe copyKey(Keyframe src) {
        Keyframe k = new Keyframe();
        k.time = src.time;
        k.interpolation = src.interpolation;
        System.arraycopy(src.xyz, 0, k.xyz, 0, 3);
        System.arraycopy(src.expr, 0, k.expr, 0, 3);
        if (src.rightHandle != null) {
            k.rightHandle = src.rightHandle.clone();
        }
        if (src.leftHandle != null) {
            k.leftHandle = src.leftHandle.clone();
        }
        return k;
    }

    /**
     * 含 Molang 的通道：按 {@link #MOLANG_SAMPLE_HZ} 在 [0, duration] 上密采样。
     * 单关键帧时每帧用当前 anim_time 求值（与 GeckoLib 可变 MathValue 一致）；
     * 多关键帧时在相邻帧之间对「各自在 t 求值后的向量」做线性插值。
     */
    private static List<Keyframe> bakeMolang(
            List<Keyframe> keys, String bone, Notes notes, float clipDurationHint) {
        if (keys.isEmpty()) {
            return keys;
        }
        float end = clipDurationHint;
        for (Keyframe kf : keys) {
            end = Math.max(end, kf.time);
        }
        if (end <= 0.0F) {
            end = 1.0F;
        }
        int samples = Math.max(2, Math.round(end * MOLANG_SAMPLE_HZ) + 1);
        List<Keyframe> sorted = new ArrayList<>(keys);
        sorted.sort(Comparator.comparingDouble(k -> k.time));
        List<Keyframe> out = new ArrayList<>(samples);
        for (int i = 0; i < samples; i++) {
            float t = end * i / (samples - 1);
            Vector3f v = sampleMolangChannel(sorted, t, bone, notes);
            Keyframe kf = new Keyframe();
            kf.time = t;
            kf.xyz[0] = v.x;
            kf.xyz[1] = v.y;
            kf.xyz[2] = v.z;
            kf.interpolation = BoneTrack.Interpolation.LINEAR;
            out.add(kf);
        }
        return out;
    }

    private static Vector3f sampleMolangChannel(List<Keyframe> keys, float time, String bone, Notes notes) {
        if (keys.size() == 1) {
            return evalKey(keys.get(0), time, bone, notes);
        }
        int i = 0;
        while (i < keys.size() && keys.get(i).time <= time) {
            i++;
        }
        if (i <= 0) {
            return evalKey(keys.get(0), time, bone, notes);
        }
        if (i >= keys.size()) {
            return evalKey(keys.get(keys.size() - 1), time, bone, notes);
        }
        Keyframe a = keys.get(i - 1);
        Keyframe b = keys.get(i);
        if (a.interpolation == BoneTrack.Interpolation.STEP) {
            return evalKey(a, time, bone, notes);
        }
        float span = b.time - a.time;
        float alpha = span <= 1.0E-6F ? 1.0F : (time - a.time) / span;
        alpha = Math.clamp(alpha, 0.0F, 1.0F);
        Vector3f va = evalKey(a, time, bone, notes);
        Vector3f vb = evalKey(b, time, bone, notes);
        return new Vector3f(
                va.x + (vb.x - va.x) * alpha,
                va.y + (vb.y - va.y) * alpha,
                va.z + (vb.z - va.z) * alpha
        );
    }

    private static Vector3f evalKey(Keyframe kf, float animTime, String bone, Notes notes) {
        float[] out = new float[3];
        for (int axis = 0; axis < 3; axis++) {
            if (kf.expr[axis] != null) {
                Float v = MolangEval.tryEval(kf.expr[axis], animTime);
                if (v == null) {
                    notes.molangFailed.add(bone);
                    out[axis] = 0.0F;
                } else {
                    out[axis] = v;
                }
            } else {
                float n = kf.xyz[axis];
                out[axis] = Float.isNaN(n) ? 0.0F : n;
            }
        }
        return new Vector3f(out[0], out[1], out[2]);
    }

    @Nullable
    private static Vector3f valueNumeric(Keyframe kf, String bone, Notes notes) {
        // bakeMolang 之后不应再有表达式；防御性再求一次
        if (kf.hasMolang()) {
            return evalKey(kf, kf.time, bone, notes);
        }
        if (Float.isNaN(kf.xyz[0]) && Float.isNaN(kf.xyz[1]) && Float.isNaN(kf.xyz[2])) {
            return null;
        }
        return new Vector3f(
                Float.isNaN(kf.xyz[0]) ? 0.0F : kf.xyz[0],
                Float.isNaN(kf.xyz[1]) ? 0.0F : kf.xyz[1],
                Float.isNaN(kf.xyz[2]) ? 0.0F : kf.xyz[2]
        );
    }

    /** 对象是否「直接就是一个值」（含 vector 键、或非时间键），而不是时间→值表。 */
    private static boolean looksLikeSingleValue(JsonObject object) {
        if (object.has("vector")) {
            return true;
        }
        Set<String> keys = object.keySet();
        if (keys.size() == 3 && keys.contains("0") && keys.contains("1") && keys.contains("2")) {
            return true;
        }
        // 只有 pre/post/lerp 而没有时间键：仍可能是单值包装，但通常出现在时间表的 value 里
        for (String key : keys) {
            try {
                Float.parseFloat(key);
            } catch (NumberFormatException e) {
                return true;
            }
        }
        return false;
    }

    private static BoneTrack.Interpolation interpolationOf(JsonObject object) {
        String mode = stringOrNull(object.get("lerp_mode"));
        if (mode != null) {
            return BoneTrack.Interpolation.parse(mode);
        }
        JsonElement lerp = object.get("lerp");
        if (lerp != null && lerp.isJsonPrimitive() && lerp.getAsJsonPrimitive().isBoolean()) {
            return lerp.getAsBoolean() ? BoneTrack.Interpolation.LINEAR : BoneTrack.Interpolation.BEZIER;
        }
        JsonElement next = object.get("next_keyframe");
        if (next != null && next.isJsonObject()) {
            JsonElement step = next.getAsJsonObject().get("step");
            if (step != null && step.isJsonPrimitive() && step.getAsBoolean()) {
                return BoneTrack.Interpolation.STEP;
            }
        }
        return BoneTrack.Interpolation.LINEAR;
    }

    private static float number(@Nullable JsonElement e, float fallback) {
        if (e == null || !e.isJsonPrimitive()) {
            return fallback;
        }
        try {
            return e.getAsFloat();
        } catch (RuntimeException ex) {
            return fallback;
        }
    }

    @Nullable
    private static String stringOrNull(@Nullable JsonElement e) {
        if (e == null || !e.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive primitive = e.getAsJsonPrimitive();
        return primitive.isString() ? primitive.getAsString() : null;
    }

    @Nullable
    private static JsonObject objectOrNull(JsonObject parent, String key) {
        JsonElement e = parent.get(key);
        return e == null || !e.isJsonObject() ? null : e.getAsJsonObject();
    }

    private static float floatOr(JsonObject o, String key, float fallback) {
        JsonElement e = o.get(key);
        return e == null || !e.isJsonPrimitive() ? fallback : number(e, fallback);
    }
}
