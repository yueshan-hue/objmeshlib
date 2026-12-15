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
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.BoneTrack;
import net.objmeshlib.api.anim.Skeleton;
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
 * <h2>已知限制</h2>
 * {@code lerp_mode: "catmullrom"} 直接映射到 {@link BoneTrack.Interpolation#CATMULL_ROM}；
 * 但贝塞尔关键帧（{@code "lerp": false} 带 {@code pre}/{@code post} 控制点）暂不烘焙曲线，
 * 按 {@link BoneTrack.Interpolation#LINEAR} 近似并<b>逐骨骼汇总告警一次</b>；
 * 通道值写成 Molang 表达式时不求值——分量里只有部分是表达式时其余分量照用（表达式按 0），
 * 整帧都是表达式时丢弃该关键帧（宁可沿用绑定姿态，也不让 {@code scale} 轨道把骨骼压成一点）。
 * {@code effects} / {@code sounds} / {@code particles} / {@code bone_order} 不解析。
 * 旋转轴序与符号按 {@link ObjMath#ORDER_XYZ} 原样取值——
 * 与 {@code GeoJsonParser} 绑定烘焙用的是同一套约定，故两者自洽，但<b>必须用真实导出件在游戏内比对验收</b>。
 */
@ApiStatus.Internal
public final class GeoAnimationLoader {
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
            AnimationClip clip = readClip(entry.getKey(), entry.getValue().getAsJsonObject(), id, skeleton);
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
    private AnimationClip readClip(String name, JsonObject anim, ResourceLocation source, Skeleton skeleton) {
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
                BoneTrack track = readTrack(bone, boneEntry.getValue().getAsJsonObject(), notes);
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
            ObjLog.warn("动画 {} 的骨骼 {} 含贝塞尔关键帧，本版本按线性近似（曲线形状会有出入）", source, notes.bezierBones);
        }
        if (!notes.molangBones.isEmpty()) {
            ObjLog.warn("动画 {} 的骨骼 {} 的通道值写的是 Molang 表达式，本库不求值（能拆出数字的分量照用，整帧都是表达式的已丢帧）", source, notes.molangBones);
        }
        if (!notes.handleBones.isEmpty()) {
            ObjLog.warn("动画 {} 的骨骼 {} 同时写了 pre / post 把手，本库只取 post 作为该帧取值", source, notes.handleBones);
        }
        if (tracks.isEmpty()) {
            return null;
        }
        // 没声明时长又拿不到关键帧时间时，兜 1 秒：0 时长会让插值除零
        float safeDuration = duration > 0.0F ? duration : 1.0F;
        return new AnimationClip(name, safeDuration, loop, 1.0F, tracks);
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
    }

    @Nullable
    private BoneTrack readTrack(String bone, JsonObject channels, Notes notes) {
        List<BoneTrack.VectorKey> position = readVectorKeys(channels.get("position"), bone, notes);
        List<BoneTrack.RotationKey> rotation = readRotationKeys(channels.get("rotation"), bone, notes);
        List<BoneTrack.VectorKey> scale = readVectorKeys(channels.get("scale"), bone, notes);
        if (position.isEmpty() && rotation.isEmpty() && scale.isEmpty()) {
            return null;
        }
        return new BoneTrack(bone,
                position.toArray(new BoneTrack.VectorKey[0]),
                rotation.toArray(new BoneTrack.RotationKey[0]),
                scale.toArray(new BoneTrack.VectorKey[0]),
                ObjMath.ORDER_XYZ);
    }

    private static List<BoneTrack.VectorKey> readVectorKeys(@Nullable JsonElement raw, String bone, Notes notes) {
        List<BoneTrack.VectorKey> out = new ArrayList<>();
        for (Keyframe kf : readKeyframes(raw, bone, notes)) {
            Vector3f v = value(kf);
            if (kf.molangComponents > 0) {
                notes.molangBones.add(bone);
            }
            if (v == null) {
                continue;
            }
            out.add(new BoneTrack.VectorKey(kf.time, v, kf.interpolation));
        }
        out.sort(Comparator.comparingDouble(BoneTrack.VectorKey::time));
        return out;
    }

    private static List<BoneTrack.RotationKey> readRotationKeys(@Nullable JsonElement raw, String bone, Notes notes) {
        List<BoneTrack.RotationKey> out = new ArrayList<>();
        for (Keyframe kf : readKeyframes(raw, bone, notes)) {
            Vector3f euler = value(kf);
            if (kf.molangComponents > 0) {
                notes.molangBones.add(bone);
            }
            if (euler == null) {
                continue;
            }
            // 存欧拉角而非只存四元数：BoneTrack 会按分量插值再组装，与 Blockbench 行为一致，
            // 单轴回转超过 180° 时不会像 nlerp 那样翻面。
            Quaternionf q = ObjMath.eulerDegreesToQuaternion(euler.x, euler.y, euler.z, ObjMath.ORDER_XYZ);
            out.add(new BoneTrack.RotationKey(kf.time, q, kf.interpolation, euler));
        }
        out.sort(Comparator.comparingDouble(BoneTrack.RotationKey::time));
        return out;
    }

    /** 一条通道解析出的中间关键帧（时间 + 原始值元素 + 插值方式）。 */
    private static final class Keyframe {
        float time;
        @Nullable
        JsonElement value;
        BoneTrack.Interpolation interpolation;
        /** 值里没能读成数字的分量个数（Molang 表达式），由调用方聚合成一条告警。 */
        int molangComponents;
    }

    /**
     * 通道值可能是「单值（全程恒定）」，也可能是「时间→值」的对象表；
     * 数组形态在 GeckoLib 导出件里不出现，但为兼容自家写法一并处理。
     */
    private static List<Keyframe> readKeyframes(@Nullable JsonElement raw, String bone, Notes notes) {
        List<Keyframe> out = new ArrayList<>();
        if (raw == null || raw.isJsonNull()) {
            return out;
        }
        if (raw.isJsonArray()) {
            // 形态 A：[[t, x, y, z], ...]（少见，防御性支持）
            for (JsonElement e : raw.getAsJsonArray()) {
                if (!e.isJsonArray()) {
                    continue;
                }
                JsonArray a = e.getAsJsonArray();
                if (a.size() < 4) {
                    continue;
                }
                Keyframe kf = new Keyframe();
                kf.time = number(a.get(0), 0.0F);
                JsonArray xyz = new JsonArray();
                for (int i = 1; i <= 3; i++) {
                    xyz.add(a.get(i));
                }
                kf.value = xyz;
                kf.interpolation = BoneTrack.Interpolation.LINEAR;
                out.add(kf);
            }
            return out;
        }
        if (!raw.isJsonObject()) {
            return out;
        }
        JsonObject object = raw.getAsJsonObject();
        if (looksLikeSingleValue(object)) {
            // 形态 B：整通道一个值 → 时间 0 的单关键帧
            Keyframe kf = new Keyframe();
            kf.time = 0.0F;
            kf.value = unwrap(object, bone, notes);
            kf.interpolation = BoneTrack.Interpolation.STEP;
            out.add(kf);
            return out;
        }
        // 形态 C：{"0.0": value, "1.5": value, ...}
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            float time;
            try {
                time = Float.parseFloat(entry.getKey());
            } catch (NumberFormatException ignored) {
                continue;
            }
            Keyframe kf = new Keyframe();
            kf.time = time;
            kf.value = unwrap(entry.getValue(), bone, notes);
            kf.interpolation = interpolationOf(entry.getValue());
            if (kf.interpolation == BoneTrack.Interpolation.BEZIER) {
                notes.bezierBones.add(bone);
                kf.interpolation = BoneTrack.Interpolation.LINEAR;
            }
            out.add(kf);
        }
        return out;
    }

    /** 对象是否「直接就是一个值」（含 vector 键、或非时间键），而不是时间→值表。 */
    private static boolean looksLikeSingleValue(JsonObject object) {
        if (object.has("vector")) {
            return true;
        }
        Set<String> keys = object.keySet();
        // 三轴向量对象：键恰为 0/1/2，与「0、1、2 秒」的时间表同形，宁可按向量处理
        if (keys.size() == 3 && keys.contains("0") && keys.contains("1") && keys.contains("2")) {
            return true;
        }
        for (String key : keys) {
            try {
                Float.parseFloat(key);
            } catch (NumberFormatException e) {
                return true;
            }
        }
        return false;
    }

    /**
     * 取出关键帧真正的值。Bedrock / GeckoLib 在这里有三种写法：
     * <ul>
     *     <li>{@code {"vector": [x,y,z]}}——GeckoLib 插件的导出形式；</li>
     *     <li>{@code {"post": [x,y,z], "lerp_mode": "catmullrom"}}——Blockbench 的 Bedrock 导出，
     *         没有单独的值字段，{@code post} 就是本帧取值（已在 Blockbench 导出器源码里核对）；</li>
     *     <li>直接就是数组 / 对象，不再包装。</li>
     * </ul>
     * 两个把手都写了（{@code pre} + {@code post}）时只取 {@code post}，并记进汇总告警。
     */
    private static JsonElement unwrap(JsonElement element, String bone, Notes notes) {
        if (element == null || !element.isJsonObject()) {
            return element;
        }
        JsonObject object = element.getAsJsonObject();
        if (object.has("vector")) {
            return object.get("vector");
        }
        boolean pre = object.has("pre");
        boolean post = object.has("post");
        if (post && pre) {
            notes.handleBones.add(bone);
        }
        if (post) {
            return object.get("post");
        }
        return pre ? object.get("pre") : element;
    }

    private static BoneTrack.Interpolation interpolationOf(JsonElement element) {
        if (element == null || !element.isJsonObject()) {
            return BoneTrack.Interpolation.LINEAR;
        }
        JsonObject object = element.getAsJsonObject();
        // Bedrock 用 lerp_mode（catmullrom / linear），GeckoLib 插件用 lerp 布尔，两者都认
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

    /** 值元素 → 三轴向量；支持数组、{@code {"0","1","2"}} / {@code {"x","y","z"}} 对象、单值。 */
    @Nullable
    private static Vector3f value(Keyframe kf) {
        JsonElement raw = kf.value;
        if (raw == null || raw.isJsonNull()) {
            return null;
        }
        int baseline = kf.molangComponents;
        if (raw.isJsonArray()) {
            JsonArray a = raw.getAsJsonArray();
            if (a.size() == 1) {
                float u = scalar(a.get(0), kf);
                return dropped(baseline, kf, 1) ? null : new Vector3f(u, u, u);
            }
            if (a.size() < 3) {
                return null;
            }
            float x = scalar(a.get(0), kf);
            float y = scalar(a.get(1), kf);
            float z = scalar(a.get(2), kf);
            return dropped(baseline, kf, 3) ? null : new Vector3f(x, y, z);
        }
        if (raw.isJsonObject()) {
            JsonObject o = raw.getAsJsonObject();
            float x = axis(o, "0", "x", kf);
            float y = axis(o, "1", "y", kf);
            float z = axis(o, "2", "z", kf);
            return dropped(baseline, kf, 3) ? null : new Vector3f(x, y, z);
        }
        if (raw.isJsonPrimitive()) {
            float u = scalar(raw, kf);
            return dropped(baseline, kf, 1) ? null : new Vector3f(u, u, u);
        }
        return null;
    }

    /**
     * 整帧所有分量都是 Molang 时返回 {@code true}，调用方据此丢弃关键帧：
     * 写成 0 会让 {@code scale} 轨道把骨骼压成一点，而丢帧等于沿用绑定姿态。
     * 只有部分轴是表达式时保留其余轴的真实值（表达式按 0）。
     */
    private static boolean dropped(int baseline, Keyframe kf, int components) {
        return kf.molangComponents - baseline >= components;
    }

    private static float axis(JsonObject o, String primaryKey, String aliasKey, Keyframe kf) {
        JsonElement e = o.get(primaryKey);
        if (e == null) {
            e = o.get(aliasKey);
        }
        return scalar(e, kf);
    }

    /** 读单个分量；字符串不是数字时视为 Molang，计入 {@code kf} 供汇总告警。 */
    private static float scalar(@Nullable JsonElement e, Keyframe kf) {
        if (e == null || !e.isJsonPrimitive()) {
            return 0.0F;
        }
        JsonPrimitive primitive = e.getAsJsonPrimitive();
        if (primitive.isNumber()) {
            return primitive.getAsFloat();
        }
        try {
            return Float.parseFloat(primitive.getAsString().trim());
        } catch (NumberFormatException ignored) {
            kf.molangComponents++;
            return 0.0F;
        }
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
