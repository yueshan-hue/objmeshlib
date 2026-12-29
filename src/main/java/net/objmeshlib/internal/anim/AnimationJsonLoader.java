package net.objmeshlib.internal.anim;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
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
import net.objmeshlib.api.math.ObjMath;
import net.objmeshlib.internal.bb.ModelSpace;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jetbrains.annotations.ApiStatus;

/**
 * 自定义骨骼动画 JSON 的加载器（内部实现）。
 *
 * <h2>格式（{@code format_version: 1}）</h2>
 * <pre>{@code
 * {
 *   "format_version": 1,
 *   "skeleton": {
 *     "bones": [                                  // 也接受 "bones": { "名字": {...} }
 *       { "name": "root" },
 *       { "name": "body",  "parent": "root", "translate": [0, 1, 0], "rotate": [0, 0, 0], "scale": [1, 1, 1] },
 *       { "name": "arm_r", "parent": "body", "translate": [0.4, 1.2, 0] }
 *     ]
 *   },
 *   "animations": {
 *     "swing": {
 *       "length": 1.2,                            // 秒；或 "frames": 24 + "fps": 20
 *       "loop": true,
 *       "speed": 1.0,
 *       "bones": {
 *         "arm_r": {
 *           "position": { "interpolation": "LINEAR", "keys": [
 *             { "time": 0.0, "value": [0.4, 1.2, 0.0] },
 *             { "time": 0.6, "value": [0.4, 1.6, 0.2], "interpolation": "STEP" }
 *           ]},
 *           "rotation": { "interpolation": "SLERP", "keys": [ [0.0, 0, 0, 0], [0.6, -90, 0, 0] ]},
 *           "scale":    { "keys": [ { "frame": 0, "value": [1, 1, 1] } ]}
 *         }
 *       }
 *     }
 *   }
 * }
 * }</pre>
 *
 * <h2>宽松规则</h2>
 * <ul>
 *     <li>关键帧可以是对象（{@code time/t/frame} + {@code value/vector/v} + 可选 {@code interpolation}），
 *         也可以是紧凑数组 {@code [time, x, y, z]}。</li>
 *     <li>{@code frame} 按 {@code fps}（默认 20，可用动画里的 {@code fps} 覆盖）折算成秒。</li>
 *     <li>旋转默认角度制，可用 {@code "rotation_units": "radians"} 改成弧度。</li>
 *     <li>骨骼不必按父子顺序写，加载器会拓扑排序；父骨骼不存在则挂到根并记一条 warn。</li>
 *     <li>没写 {@code skeleton} 时自动生成一根 {@code root}，动画仍可驱动它做整体变换。</li>
 * </ul>
 */
@ApiStatus.Internal
public final class AnimationJsonLoader {
    public static final int SUPPORTED_FORMAT_VERSION = 1;

    @Nullable
    private final ResourceManager resources;

    public AnimationJsonLoader(ResourceManager resources) {
        this.resources = resources;
    }

    /** 读取并解析；文件不存在返回 {@code null}。 */
    @Nullable
    public AnimationResource load(ResourceLocation location) throws IOException {
        Resource resource = this.resources.getResource(location).orElse(null);
        if (resource == null) {
            return null;
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(resource.open(), StandardCharsets.UTF_8))) {
            JsonElement root = JsonParser.parseReader(reader);
            return load(location, root);
        } catch (com.google.gson.JsonParseException e) {
            throw new ObjParseException("动画 JSON 语法错误", location, e);
        }
    }

    public AnimationResource load(ResourceLocation location, JsonElement root) {
        if (root == null || !root.isJsonObject()) {
            throw new ObjParseException("动画文件根节点必须是对象", location);
        }
        JsonObject json = root.getAsJsonObject();
        int version = intOr(json, "format_version", SUPPORTED_FORMAT_VERSION);
        if (version > SUPPORTED_FORMAT_VERSION) {
            ObjLog.warn("动画 {} 的 format_version={} 高于本库支持的 {}，按已知字段尽力解析",
                    location, version, SUPPORTED_FORMAT_VERSION);
        }
        boolean radians = "radians".equalsIgnoreCase(strOr(json, "rotation_units", "degrees"));

        Skeleton skeleton = readSkeleton(json, location);
        Map<String, AnimationClip> clips = new LinkedHashMap<>();
        JsonElement animations = json.get("animations");
        if (animations != null && animations.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : animations.getAsJsonObject().entrySet()) {
                if (entry.getValue().isJsonObject()) {
                    AnimationClip clip = readClip(entry.getKey(), entry.getValue().getAsJsonObject(), skeleton, radians, location);
                    clips.put(clip.name(), clip);
                }
            }
        }
        if (clips.isEmpty()) {
            ObjLog.debug("动画资源 {} 只有骨架、没有 animations", location);
        }
        AnimationResource resource = new AnimationResource(location, skeleton, clips);
        // 自带骨架的自定义 JSON：此时不知道会被哪个模型播放，先记下「仍是文件单位」，
        // 实例绑定到记录了模型空间的骨架（原版 json / geo）时再换算。
        ModelSpace.markFileUnitCustom(resource);
        return resource;
    }

    // ------------------------------------------------------------------
    // 骨架
    // ------------------------------------------------------------------

    private Skeleton readSkeleton(JsonObject json, ResourceLocation location) {
        List<BoneDef> defs = new ArrayList<>();
        JsonElement skeletonElement = json.get("skeleton");
        if (skeletonElement != null) {
            JsonElement bones = skeletonElement.isJsonObject() ? skeletonElement.getAsJsonObject().get("bones") : skeletonElement;
            collectBoneDefs(bones, defs, location);
        }
        if (defs.isEmpty()) {
            return Skeleton.SINGLE_ROOT;
        }
        List<BoneDef> ordered = topoSort(defs, location);
        Skeleton.Builder builder = Skeleton.builder();
        for (BoneDef def : ordered) {
            builder.bone(def.name, def.parent, def.translate, def.rotate, def.scale);
        }
        return builder.build();
    }

    /** 兼容「数组」与「对象映射」两种骨骼写法。 */
    private void collectBoneDefs(@Nullable JsonElement bones, List<BoneDef> out, ResourceLocation location) {
        if (bones == null) {
            return;
        }
        if (bones.isJsonArray()) {
            for (JsonElement element : bones.getAsJsonArray()) {
                if (element.isJsonObject()) {
                    out.add(readBoneDef(element.getAsJsonObject(), location));
                }
            }
        } else if (bones.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : bones.getAsJsonObject().entrySet()) {
                if (entry.getValue().isJsonObject()) {
                    JsonObject o = entry.getValue().getAsJsonObject();
                    if (!o.has("name")) {
                        o.addProperty("name", entry.getKey());
                    }
                    out.add(readBoneDef(o, location));
                } else if (entry.getValue().isJsonNull()) {
                    JsonObject o = new JsonObject();
                    o.addProperty("name", entry.getKey());
                    out.add(readBoneDef(o, location));
                }
            }
        }
    }

    private BoneDef readBoneDef(JsonObject o, ResourceLocation location) {
        BoneDef def = new BoneDef();
        def.name = strOr(o, "name", null);
        if (def.name == null) {
            throw new ObjParseException("骨骼缺少 name", location);
        }
        def.parent = strOr(o, "parent", null);
        def.translate = vec(o, "translate", def.translate);
        def.rotate = vec(o, "rotate", def.rotate);
        def.scale = vec(o, "scale", def.scale);
        return def;
    }

    /** 父骨骼必须排在子骨骼前面；用 DFS 排序，遇到环或缺父时降级为根。 */
    private List<BoneDef> topoSort(List<BoneDef> defs, ResourceLocation location) {
        Map<String, BoneDef> byName = new HashMap<>();
        for (BoneDef def : defs) {
            if (byName.putIfAbsent(def.name, def) != null) {
                ObjLog.warn("骨架里有重名骨骼 {}，后面的定义被忽略 ({})", def.name, location);
            }
        }
        List<BoneDef> ordered = new ArrayList<>(defs.size());
        Map<String, Boolean> visiting = new HashMap<>();
        Map<String, Boolean> done = new HashMap<>();
        Deque<String> stack = new ArrayDeque<>();
        for (BoneDef def : defs) {
            visit(def, byName, visiting, done, ordered, stack, location);
        }
        return ordered;
    }

    private void visit(
            BoneDef def,
            Map<String, BoneDef> byName,
            Map<String, Boolean> visiting,
            Map<String, Boolean> done,
            List<BoneDef> ordered,
            Deque<String> stack,
            ResourceLocation location
    ) {
        if (Boolean.TRUE.equals(done.get(def.name))) {
            return;
        }
        if (Boolean.TRUE.equals(visiting.get(def.name))) {
            ObjLog.warn("骨架存在循环父子关系 {}，已断开 ({})", stack, location);
            def.parent = null;
            return;
        }
        visiting.put(def.name, true);
        stack.push(def.name);
        if (def.parent != null && !def.parent.equals(def.name)) {
            BoneDef parent = byName.get(def.parent);
            if (parent == null) {
                ObjLog.warn("骨骼 {} 的父骨骼 {} 不存在，挂到根 ({})", def.name, def.parent, location);
                def.parent = null;
            } else {
                visit(parent, byName, visiting, done, ordered, stack, location);
            }
        }
        stack.pop();
        visiting.put(def.name, false);
        done.put(def.name, true);
        ordered.add(def);
    }

    /** 可变的中转结构，避免 record 里塞一堆默认值。 */
    private static final class BoneDef {
        String name;
        @Nullable
        String parent;
        Vector3f translate = new Vector3f();
        Vector3f rotate = new Vector3f();
        Vector3f scale = new Vector3f(1.0F, 1.0F, 1.0F);
    }

    // ------------------------------------------------------------------
    // 动画
    // ------------------------------------------------------------------

    private AnimationClip readClip(String name, JsonObject json, Skeleton skeleton, boolean radians, ResourceLocation location) {
        return readClip(name, json, skeleton, radians, location, null);
    }

    private AnimationClip readClip(String name, JsonObject json, Skeleton skeleton, boolean radians, ResourceLocation location,
                                   @Nullable ModelSpace.Space space) {
        float fps = Math.max(1.0F, floatOr(json, "fps", 20.0F));
        float length;
        if (json.has("length")) {
            length = floatOr(json, "length", 0.0F);
        } else if (json.has("duration")) {
            length = floatOr(json, "duration", 0.0F);
        } else if (json.has("frames")) {
            length = floatOr(json, "frames", 0.0F) / fps;
        } else {
            // 没写时长就用最晚的关键帧时间
            length = 0.0F;
        }
        boolean loop = booleanOr(json, "loop", false) || "loop".equalsIgnoreCase(strOr(json, "play_mode", ""));
        float speed = floatOr(json, "speed", 1.0F);

        List<BoneTrack> tracks = new ArrayList<>();
        JsonElement bones = json.get("bones");
        float maxKey = 0.0F;
        if (bones != null && bones.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : bones.getAsJsonObject().entrySet()) {
                if (!entry.getValue().isJsonObject()) {
                    continue;
                }
                if (!skeleton.hasBone(entry.getKey())) {
                    ObjLog.debug("动画 {} 驱动了骨架里不存在的骨骼 {}（渲染时会被忽略）", name, entry.getKey());
                }
                JsonObject boneJson = entry.getValue().getAsJsonObject();
                String defaultInterp = strOr(boneJson, "interpolation", "LINEAR");
                BoneTrack.VectorKey[] position = vectorKeys(boneJson.get("position"), defaultInterp, fps, location);
                BoneTrack.RotationKey[] rotation = rotationKeys(boneJson.get("rotation"), defaultInterp, fps, radians, location);
                BoneTrack.VectorKey[] scale = vectorKeys(boneJson.get("scale"), defaultInterp, fps, location);
                BoneTrack.VisibilityKey[] visibility = visibilityKeys(boneJson.get("visibility"), defaultInterp, fps, location);
                for (BoneTrack.VectorKey key : position) {
                    maxKey = Math.max(maxKey, key.time());
                }
                for (BoneTrack.RotationKey key : rotation) {
                    maxKey = Math.max(maxKey, key.time());
                }
                for (BoneTrack.VectorKey key : scale) {
                    maxKey = Math.max(maxKey, key.time());
                }
                for (BoneTrack.VisibilityKey key : visibility) {
                    maxKey = Math.max(maxKey, key.time());
                }
                if (position.length == 0 && rotation.length == 0 && scale.length == 0 && visibility.length == 0) {
                    continue;
                }
                BoneTrack track = new BoneTrack(entry.getKey(), position, rotation, scale, visibility, ObjMath.ORDER_XYZ);
                // 目标骨架记录了模型空间（原版 json 顶点已乘 scale、可能翻 Z）时，position 关键帧同步换算。
                if (space != null && !space.identityDelta()) {
                    track = ModelSpace.convertTrack(track, space);
                }
                tracks.add(track);
            }
        }
        if (length <= 0.0F) {
            length = maxKey > 0.0F ? maxKey : 1.0F / fps;
        }
        List<AnimationEvent> events = new ArrayList<>();
        try {
            AnimationEventParser.readCustomClipEvents(json, events);
            AnimationEventParser.sort(events);
        } catch (Exception ex) {
            ObjLog.warn("动画 {}/{} 的 events 解析失败，已跳过：{}", location, name, ex.toString());
            events = List.of();
        }
        float eventMax = 0.0F;
        for (AnimationEvent event : events) {
            eventMax = Math.max(eventMax, event.time());
        }
        float safeLength = Math.max(length, eventMax);
        return new AnimationClip(name, safeLength, loop, speed, tracks, events);
    }

    private BoneTrack.VectorKey[] vectorKeys(@Nullable JsonElement track, String defaultInterp, float fps, ResourceLocation location) {
        List<BoneTrack.VectorKey> out = new ArrayList<>();
        if (track == null || !track.isJsonObject()) {
            return out.toArray(new BoneTrack.VectorKey[0]);
        }
        String trackInterp = strOr(track.getAsJsonObject(), "interpolation", defaultInterp);
        for (JsonElement element : keyList(track.getAsJsonObject(), location)) {
            ParsedKey parsed = parseKey(element, trackInterp, fps, location);
            if (parsed == null) {
                continue;
            }
            out.add(new BoneTrack.VectorKey(parsed.time, parsed.value, BoneTrack.Interpolation.parse(parsed.interpolation)));
        }
        out.sort((a, b) -> Float.compare(a.time(), b.time()));
        return out.toArray(new BoneTrack.VectorKey[0]);
    }


    /**
     * Part visibility track. First component / scalar / boolean; &gt; 0.5 or true means visible.
     * Supports custom {@code keys}/{@code frames} and Bedrock-style time-keyed maps. Default STEP.
     */
    private BoneTrack.VisibilityKey[] visibilityKeys(
            @Nullable JsonElement track, String defaultInterp, float fps, ResourceLocation location) {
        List<BoneTrack.VisibilityKey> out = new ArrayList<>();
        if (track == null || track.isJsonNull()) {
            return out.toArray(new BoneTrack.VisibilityKey[0]);
        }
        if (track.isJsonPrimitive() || track.isJsonArray()) {
            Boolean vis = parseVisibilityValue(track);
            if (vis != null) {
                out.add(new BoneTrack.VisibilityKey(0.0F, vis, BoneTrack.Interpolation.STEP));
            }
            return out.toArray(new BoneTrack.VisibilityKey[0]);
        }
        if (!track.isJsonObject()) {
            return out.toArray(new BoneTrack.VisibilityKey[0]);
        }
        JsonObject trackObj = track.getAsJsonObject();
        String trackInterp = strOr(trackObj, "interpolation", defaultInterp);
        List<JsonElement> keys = keyList(trackObj, location);
        if (keys.isEmpty()) {
            for (Map.Entry<String, JsonElement> entry : trackObj.entrySet()) {
                if ("interpolation".equals(entry.getKey())) {
                    continue;
                }
                float time;
                try {
                    time = Float.parseFloat(entry.getKey());
                } catch (NumberFormatException e) {
                    continue;
                }
                Boolean vis = parseVisibilityValue(entry.getValue());
                if (vis == null) {
                    continue;
                }
                BoneTrack.Interpolation interp = BoneTrack.Interpolation.parse(trackInterp);
                if (interp != BoneTrack.Interpolation.LINEAR) {
                    interp = BoneTrack.Interpolation.STEP;
                }
                out.add(new BoneTrack.VisibilityKey(time, vis, interp));
            }
        } else {
            for (JsonElement element : keys) {
                ParsedKey parsed = parseKey(element, trackInterp, fps, location);
                if (parsed == null) {
                    continue;
                }
                boolean visible = parsed.value.x > 0.5F;
                if (element.isJsonObject()) {
                    JsonElement rawVal = firstPresent(element.getAsJsonObject(), "value", "vector", "v");
                    Boolean fromRaw = parseVisibilityValue(rawVal);
                    if (fromRaw != null) {
                        visible = fromRaw;
                    }
                }
                BoneTrack.Interpolation interp = BoneTrack.Interpolation.parse(
                        parsed.interpolation == null ? trackInterp : parsed.interpolation);
                if (interp != BoneTrack.Interpolation.LINEAR) {
                    interp = BoneTrack.Interpolation.STEP;
                }
                out.add(new BoneTrack.VisibilityKey(parsed.time, visible, interp));
            }
        }
        out.sort((a, b) -> Float.compare(a.time(), b.time()));
        return out.toArray(new BoneTrack.VisibilityKey[0]);
    }

    @Nullable
    private static Boolean parseVisibilityValue(@Nullable JsonElement value) {
        if (value == null || value.isJsonNull()) {
            return null;
        }
        if (value.isJsonPrimitive()) {
            JsonPrimitive p = value.getAsJsonPrimitive();
            if (p.isBoolean()) {
                return p.getAsBoolean();
            }
            if (p.isNumber()) {
                return p.getAsFloat() > 0.5F;
            }
            String s = p.getAsString().trim();
            if ("true".equalsIgnoreCase(s) || "1".equals(s)) {
                return true;
            }
            if ("false".equalsIgnoreCase(s) || "0".equals(s)) {
                return false;
            }
            try {
                return Float.parseFloat(s) > 0.5F;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (value.isJsonArray()) {
            JsonArray a = value.getAsJsonArray();
            if (a.isEmpty()) {
                return null;
            }
            return parseVisibilityValue(a.get(0));
        }
        if (value.isJsonObject()) {
            JsonObject o = value.getAsJsonObject();
            JsonElement inner = firstPresent(o, "post", "vector", "value", "x", "0");
            return parseVisibilityValue(inner);
        }
        return null;
    }
    private BoneTrack.RotationKey[] rotationKeys(
            @Nullable JsonElement track,
            String defaultInterp,
            float fps,
            boolean radians,
            ResourceLocation location
    ) {
        List<BoneTrack.RotationKey> out = new ArrayList<>();
        if (track == null || !track.isJsonObject()) {
            return out.toArray(new BoneTrack.RotationKey[0]);
        }
        String trackInterp = strOr(track.getAsJsonObject(), "interpolation", defaultInterp);
        for (JsonElement element : keyList(track.getAsJsonObject(), location)) {
            ParsedKey parsed = parseKey(element, trackInterp, fps, location);
            if (parsed == null) {
                continue;
            }
            String interp = parsed.interpolation == null ? trackInterp : parsed.interpolation;
            // 旋转轨道的 LINEAR 在线性族里等价于 nlerp，交给 BoneTrack 决定具体实现
            Quaternionf q = new Quaternionf().rotationXYZ(
                    parsed.value.x * (radians ? 1.0F : ObjMath.DEG_TO_RAD),
                    parsed.value.y * (radians ? 1.0F : ObjMath.DEG_TO_RAD),
                    parsed.value.z * (radians ? 1.0F : ObjMath.DEG_TO_RAD)
            );
            out.add(new BoneTrack.RotationKey(parsed.time, q, BoneTrack.Interpolation.parse(interp)));
        }
        out.sort((a, b) -> Float.compare(a.time(), b.time()));
        return out.toArray(new BoneTrack.RotationKey[0]);
    }

    /** 一个解析好的关键帧（时间已经是秒，向量已按缺省补齐）。 */
    private static final class ParsedKey {
        float time;
        Vector3f value = new Vector3f();
        @Nullable
        String interpolation;
    }

    @Nullable
    private ParsedKey parseKey(JsonElement element, String defaultInterp, float fps, ResourceLocation location) {
        ParsedKey key = new ParsedKey();
        key.interpolation = defaultInterp;
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            if (array.size() < 4) {
                throw new ObjParseException("紧凑关键帧需要 [time, x, y, z]，实际 " + array + " 个分量", location);
            }
            key.time = array.get(0).getAsFloat();
            key.value.set(array.get(1).getAsFloat(), array.get(2).getAsFloat(), array.get(3).getAsFloat());
            return key;
        }
        if (!element.isJsonObject()) {
            ObjLog.warn("无法识别的关键帧格式: {} ({})", element, location);
            return null;
        }
        JsonObject o = element.getAsJsonObject();
        if (o.has("time")) {
            key.time = o.get("time").getAsFloat();
        } else if (o.has("t")) {
            key.time = o.get("t").getAsFloat();
        } else if (o.has("frame")) {
            key.time = o.get("frame").getAsFloat() / fps;
        } else {
            throw new ObjParseException("关键帧缺少 time / t / frame", location);
        }
        JsonElement value = firstPresent(o, "value", "vector", "v", "xyz", "euler");
        if (value != null) {
            readInto(value, key.value, location);
        }
        if (o.has("interpolation") && !o.get("interpolation").isJsonNull()) {
            key.interpolation = o.get("interpolation").getAsString();
        }
        return key;
    }

    /** 允许 {@code "keys": [...]}，也允许直接把轨道写成数组 {@code "position": [...]}。 */
    private List<JsonElement> keyList(JsonObject track, ResourceLocation location) {
        JsonElement keys = track.get("keys");
        if (keys == null) {
            keys = track.get("frames");
        }
        List<JsonElement> out = new ArrayList<>();
        if (keys != null && keys.isJsonArray()) {
            for (JsonElement element : keys.getAsJsonArray()) {
                out.add(element);
            }
        } else if (keys != null && keys.isJsonObject()) {
            // {"0.0": [..], "0.5": [..]} 这种「时间作键」的写法
            for (Map.Entry<String, JsonElement> entry : keys.getAsJsonObject().entrySet()) {
                JsonObject wrapper = new JsonObject();
                try {
                    wrapper.addProperty("time", Float.parseFloat(entry.getKey()));
                } catch (NumberFormatException e) {
                    throw new ObjParseException("时间键 \"" + entry.getKey() + "\" 不是数字", location, e);
                }
                wrapper.add("value", entry.getValue());
                out.add(wrapper);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // JSON 取值小工具（不依赖 GsonHelper，方便纯 JVM 单测）
    // ------------------------------------------------------------------

    @Nullable
    private static JsonElement firstPresent(JsonObject o, String... keys) {
        for (String key : keys) {
            JsonElement element = o.get(key);
            if (element != null && !element.isJsonNull()) {
                return element;
            }
        }
        return null;
    }

    private static Vector3f vec(JsonObject o, String key, Vector3f fallback) {
        JsonElement element = o.get(key);
        if (element == null || element.isJsonNull()) {
            return fallback;
        }
        Vector3f out = new Vector3f(fallback);
        readInto(element, out, null);
        return out;
    }

    /** 支持 {@code [x,y,z]} 与 {@code {x,y,z}} 两种向量写法；缺分量按 0（scale 由调用方给默认）。 */
    private static void readInto(JsonElement element, Vector3f out, @Nullable ResourceLocation location) {
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            out.set(num(array, 0, out.x), num(array, 1, out.y), num(array, 2, out.z));
        } else if (element.isJsonObject()) {
            JsonObject o = element.getAsJsonObject();
            out.set(floatOr(o, "x", out.x), floatOr(o, "y", out.y), floatOr(o, "z", out.z));
        } else if (element.isJsonPrimitive()) {
            float value = element.getAsFloat();
            out.set(value, value, value);
        } else if (location != null) {
            throw new ObjParseException("无法把 " + element + " 当作向量", location);
        }
    }

    private static float num(JsonArray array, int index, float fallback) {
        return index < array.size() && !array.get(index).isJsonNull() ? array.get(index).getAsFloat() : fallback;
    }

    private static float floatOr(JsonObject o, String key, float fallback) {
        JsonElement element = o.get(key);
        return element == null || element.isJsonNull() ? fallback : element.getAsFloat();
    }

    private static int intOr(JsonObject o, String key, int fallback) {
        JsonElement element = o.get(key);
        if (element == null || element.isJsonNull()) {
            return fallback;
        }
        try {
            if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
                return element.getAsInt();
            }
            String s = element.getAsString().trim();
            // 接受 "1" / "1.0" / "1.0.0"：取主版本号
            int dot = s.indexOf('.');
            if (dot >= 0) {
                s = s.substring(0, dot);
            }
            return Integer.parseInt(s);
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static boolean booleanOr(JsonObject o, String key, boolean fallback) {
        JsonElement element = o.get(key);
        return element == null || element.isJsonNull() ? fallback : element.getAsBoolean();
    }

    /** 字符串取值；空串视为缺省（从而退回 fallback）。 */
    @Nullable
    private static String strOr(JsonObject o, String key, @Nullable String fallback) {
        JsonElement element = o.get(key);
        if (element == null || element.isJsonNull()) {
            return fallback;
        }
        String s = element.getAsString().trim();
        return s.isEmpty() ? fallback : s;
    }
    /**
     * 用调用方提供的骨架解析 animations（忽略 JSON 内 skeleton）。
     * 供原版 java model 把 elements[] 合成骨骼后挂内嵌剪辑。
     */
    public static AnimationResource loadClipsOnto(ResourceLocation location, JsonObject json, Skeleton skeleton) {
        if (json == null) {
            throw new ObjParseException("动画对象为 null", location);
        }
        if (skeleton == null) {
            throw new ObjParseException("骨架为 null", location);
        }
        AnimationJsonLoader loader = new AnimationJsonLoader(null);
        boolean radians = "radians".equalsIgnoreCase(strOr(json, "rotation_units", "degrees"));
        Map<String, AnimationClip> clips = new LinkedHashMap<>();
        JsonElement animations = json.get("animations");
        if (animations != null && animations.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : animations.getAsJsonObject().entrySet()) {
                if (entry.getValue().isJsonObject()) {
                    AnimationClip clip = loader.readClip(entry.getKey(), entry.getValue().getAsJsonObject(), skeleton, radians, location,
                            ModelSpace.recalled(skeleton));
                    clips.put(clip.name(), clip);
                }
            }
        }
        return new AnimationResource(location, skeleton, clips);
    }

}
