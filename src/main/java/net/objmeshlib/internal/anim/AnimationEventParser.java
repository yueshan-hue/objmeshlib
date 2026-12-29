package net.objmeshlib.internal.anim;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.objmeshlib.api.anim.AnimationEvent;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 从 bbmodel / Bedrock·GeckoLib / 本库自定义 JSON 抽取 {@link AnimationEvent}。
 * 畸形数据跳过单条，不抛到加载流程。
 */
@ApiStatus.Internal
public final class AnimationEventParser {
    private AnimationEventParser() {
    }

    public static List<AnimationEvent> sort(List<AnimationEvent> events) {
        events.sort(Comparator.comparingDouble(AnimationEvent::time));
        return events;
    }

    /** Bedrock / GeckoLib 动画对象上的 particle_effects / sound_effects / timeline / 别名。 */
    public static void readBedrockChannels(JsonObject anim, List<AnimationEvent> out) {
        if (anim == null) {
            return;
        }
        readTimedMap(anim.get("particle_effects"), AnimationEvent.Kind.PARTICLE, out);
        readTimedMap(anim.get("particles"), AnimationEvent.Kind.PARTICLE, out);
        readTimedMap(anim.get("sound_effects"), AnimationEvent.Kind.SOUND, out);
        readTimedMap(anim.get("sounds"), AnimationEvent.Kind.SOUND, out);
        readTimedMap(anim.get("effects"), AnimationEvent.Kind.EFFECT, out);
        readTimeline(anim.get("timeline"), out);
        readTimeline(anim.get("instructions"), out);
    }

    /** 本库自定义剪辑上的 events[]，以及可选的 Bedrock 风格通道。 */
    public static void readCustomClipEvents(JsonObject clipJson, List<AnimationEvent> out) {
        if (clipJson == null) {
            return;
        }
        JsonElement events = clipJson.get("events");
        if (events != null && events.isJsonArray()) {
            for (JsonElement el : events.getAsJsonArray()) {
                AnimationEvent ev = readEventObject(el, null);
                if (ev != null) {
                    out.add(ev);
                }
            }
        }
        readBedrockChannels(clipJson, out);
    }

    /**
     * Blockbench effects animator 的 keyframes（与骨骼 keyframes 同形：
     * 数组 / 时间键对象 / 通道分组）。
     */
    public static void readBbEffectKeyframes(@Nullable JsonElement raw, List<AnimationEvent> out) {
        if (raw == null || raw.isJsonNull()) {
            return;
        }
        if (raw.isJsonArray()) {
            for (JsonElement el : raw.getAsJsonArray()) {
                AnimationEvent ev = readBbKeyframe(el, null);
                if (ev != null) {
                    out.add(ev);
                }
            }
            return;
        }
        if (!raw.isJsonObject()) {
            return;
        }
        JsonObject obj = raw.getAsJsonObject();
        boolean perChannel = false;
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            String k = e.getKey();
            if ("particle".equalsIgnoreCase(k) || "sound".equalsIgnoreCase(k)
                    || "timeline".equalsIgnoreCase(k) || "instruction".equalsIgnoreCase(k)
                    || "effect".equalsIgnoreCase(k)) {
                perChannel = true;
                break;
            }
        }
        if (perChannel) {
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                JsonElement val = e.getValue();
                if (val != null && val.isJsonArray()) {
                    for (JsonElement el : val.getAsJsonArray()) {
                        AnimationEvent ev = readBbKeyframe(el, e.getKey());
                        if (ev != null) {
                            out.add(ev);
                        }
                    }
                } else {
                    AnimationEvent ev = readBbKeyframe(val, e.getKey());
                    if (ev != null) {
                        out.add(ev);
                    }
                }
            }
            return;
        }
        // 时间作键
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            try {
                float time = Float.parseFloat(e.getKey());
                JsonElement val = e.getValue();
                if (val != null && val.isJsonArray()) {
                    for (JsonElement el : val.getAsJsonArray()) {
                        AnimationEvent ev = readBbKeyframe(el, null);
                        if (ev != null) {
                            out.add(new AnimationEvent(time, ev.kind(), ev.id(), ev.locator(), ev.script(), ev.data()));
                        }
                    }
                } else {
                    AnimationEvent ev = readBbKeyframe(val, null);
                    if (ev != null) {
                        out.add(time == ev.time()
                                ? ev
                                : new AnimationEvent(time, ev.kind(), ev.id(), ev.locator(), ev.script(), ev.data()));
                    }
                }
            } catch (NumberFormatException ignored) {
                AnimationEvent ev = readBbKeyframe(e.getValue(), null);
                if (ev != null) {
                    out.add(ev);
                }
            }
        }
    }

    private static void readTimedMap(@Nullable JsonElement raw, AnimationEvent.Kind kind, List<AnimationEvent> out) {
        if (raw == null || !raw.isJsonObject()) {
            return;
        }
        for (Map.Entry<String, JsonElement> e : raw.getAsJsonObject().entrySet()) {
            float time;
            try {
                time = Float.parseFloat(e.getKey());
            } catch (NumberFormatException ex) {
                continue;
            }
            JsonElement val = e.getValue();
            if (val == null || val.isJsonNull()) {
                continue;
            }
            if (val.isJsonArray()) {
                for (JsonElement el : val.getAsJsonArray()) {
                    AnimationEvent ev = readEffectPayload(el, kind, time);
                    if (ev != null) {
                        out.add(ev);
                    }
                }
            } else {
                AnimationEvent ev = readEffectPayload(val, kind, time);
                if (ev != null) {
                    out.add(ev);
                }
            }
        }
    }

    private static void readTimeline(@Nullable JsonElement raw, List<AnimationEvent> out) {
        if (raw == null || !raw.isJsonObject()) {
            return;
        }
        for (Map.Entry<String, JsonElement> e : raw.getAsJsonObject().entrySet()) {
            float time;
            try {
                time = Float.parseFloat(e.getKey());
            } catch (NumberFormatException ex) {
                continue;
            }
            JsonElement val = e.getValue();
            if (val == null || val.isJsonNull()) {
                continue;
            }
            if (val.isJsonArray()) {
                int i = 0;
                for (JsonElement el : val.getAsJsonArray()) {
                    String script = asLooseString(el);
                    if (script != null && !script.isEmpty()) {
                        out.add(new AnimationEvent(time, AnimationEvent.Kind.INSTRUCTION, "timeline_" + i++, null, script, null));
                    }
                }
            } else {
                String script = asLooseString(val);
                if (script != null && !script.isEmpty()) {
                    out.add(new AnimationEvent(time, AnimationEvent.Kind.INSTRUCTION, "timeline", null, script, null));
                }
            }
        }
    }

    @Nullable
    private static AnimationEvent readEffectPayload(JsonElement el, AnimationEvent.Kind kind, float time) {
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (el.isJsonPrimitive()) {
            String id = asLooseString(el);
            return id == null || id.isEmpty() ? null : new AnimationEvent(time, kind, id);
        }
        if (!el.isJsonObject()) {
            return null;
        }
        JsonObject o = el.getAsJsonObject();
        String id = firstString(o, "effect", "id", "name", "particle", "sound", "identifier");
        String locator = firstString(o, "locator", "loc", "bone", "bind_to");
        String script = firstString(o, "script", "pre_effect_script", "expression", "molang");
        String data = firstString(o, "data", "file", "path");
        if ((id == null || id.isEmpty()) && (script == null || script.isEmpty())) {
            return null;
        }
        return new AnimationEvent(time, kind, id == null ? "" : id, locator, script, data);
    }

    @Nullable
    private static AnimationEvent readEventObject(JsonElement el, @Nullable AnimationEvent.Kind defaultKind) {
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (el.isJsonPrimitive()) {
            return null;
        }
        if (!el.isJsonObject()) {
            return null;
        }
        JsonObject o = el.getAsJsonObject();
        float time = floatOr(o, "time", floatOr(o, "t", floatOr(o, "frame", 0.0F)));
        // frame without fps: treat as seconds if no explicit time (custom format docs use seconds)
        if (!o.has("time") && !o.has("t") && o.has("frame")) {
            float fps = floatOr(o, "fps", 20.0F);
            if (fps > 0.0F) {
                time = floatOr(o, "frame", 0.0F) / fps;
            }
        }
        String type = firstString(o, "type", "kind", "channel");
        AnimationEvent.Kind kind = type != null ? AnimationEvent.Kind.parse(type) : (defaultKind == null ? AnimationEvent.Kind.EFFECT : defaultKind);
        String id = firstString(o, "id", "effect", "name", "particle", "sound", "action", "identifier");
        String locator = firstString(o, "locator", "loc", "bone");
        String script = firstString(o, "script", "instruction", "command", "expression");
        String data = firstString(o, "data", "payload", "file");
        if ((id == null || id.isEmpty()) && (script == null || script.isEmpty())) {
            return null;
        }
        return new AnimationEvent(time, kind, id == null ? "" : id, locator, script, data);
    }

    @Nullable
    private static AnimationEvent readBbKeyframe(JsonElement element, @Nullable String channelHint) {
        if (element == null || !element.isJsonObject()) {
            return null;
        }
        JsonObject kf = element.getAsJsonObject();
        String channel = firstString(kf, "channel");
        if (channel == null) {
            channel = channelHint;
        }
        if (channel == null) {
            return null;
        }
        String ch = channel.toLowerCase(Locale.ROOT);
        AnimationEvent.Kind kind;
        switch (ch) {
            case "particle", "particles" -> kind = AnimationEvent.Kind.PARTICLE;
            case "sound", "sounds" -> kind = AnimationEvent.Kind.SOUND;
            case "timeline", "instruction", "instructions" -> kind = AnimationEvent.Kind.INSTRUCTION;
            case "effect", "effects" -> kind = AnimationEvent.Kind.EFFECT;
            case "position", "rotation", "scale", "visibility" -> {
                return null;
            }
            default -> kind = AnimationEvent.Kind.EFFECT;
        }
        float time = floatOr(kf, "time", 0.0F);
        JsonElement points = kf.get("data_points");
        JsonObject dp = null;
        if (points != null && points.isJsonArray() && !points.getAsJsonArray().isEmpty()) {
            JsonElement first = points.getAsJsonArray().get(0);
            if (first != null && first.isJsonObject()) {
                dp = first.getAsJsonObject();
            } else if (first != null && first.isJsonPrimitive()) {
                String id = asLooseString(first);
                return id == null ? null : new AnimationEvent(time, kind, id);
            }
        }
        if (dp == null && (kf.has("effect") || kf.has("script") || kf.has("value"))) {
            dp = kf;
        }
        if (dp == null) {
            return null;
        }
        String id = firstString(dp, "effect", "id", "name", "particle", "sound", "identifier", "x");
        String locator = firstString(dp, "locator", "loc", "bone", "bind_to");
        String script = firstString(dp, "script", "instruction", "command", "expression", "y");
        String data = firstString(dp, "file", "data", "path", "z");
        // timeline 常把整段脚本放在 script；若 x 像路径则当 id
        if (kind == AnimationEvent.Kind.INSTRUCTION) {
            if ((script == null || script.isEmpty()) && id != null && (id.contains(" ") || id.startsWith("/") || id.startsWith("@"))) {
                script = id;
                id = "timeline";
            }
            if ((id == null || id.isEmpty()) && script != null && !script.isEmpty()) {
                id = "timeline";
            }
        }
        if ((id == null || id.isEmpty()) && (script == null || script.isEmpty())) {
            return null;
        }
        return new AnimationEvent(time, kind, id == null ? "" : id, locator, script, data);
    }

    @Nullable
    private static String firstString(JsonObject o, String... keys) {
        for (String key : keys) {
            if (!o.has(key) || o.get(key).isJsonNull()) {
                continue;
            }
            String s = asLooseString(o.get(key));
            if (s != null && !s.isEmpty()) {
                return s;
            }
        }
        return null;
    }

    @Nullable
    private static String asLooseString(@Nullable JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (el.isJsonPrimitive()) {
            JsonPrimitive p = el.getAsJsonPrimitive();
            return p.isString() ? p.getAsString() : p.getAsString();
        }
        if (el.isJsonArray() && !el.getAsJsonArray().isEmpty()) {
            return asLooseString(el.getAsJsonArray().get(0));
        }
        return null;
    }

    private static float floatOr(JsonObject o, String key, float def) {
        if (!o.has(key) || o.get(key).isJsonNull()) {
            return def;
        }
        try {
            JsonElement el = o.get(key);
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
                return el.getAsFloat();
            }
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                return Float.parseFloat(el.getAsString());
            }
        } catch (Exception ignored) {
        }
        return def;
    }
}
