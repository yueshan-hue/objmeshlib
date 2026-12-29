package net.objmeshlib.api.anim;

import java.util.Locale;
import java.util.Objects;

/**
 * 剪辑时间轴上的一次事件：特效 / 粒子 / 音效 / 指令（特殊动作）。
 *
 * <p>由 {@code .bbmodel}、GeckoLib/Bedrock {@code .animation.json}、本库自定义动画 JSON
 * 或 {@link AnimationBuilder} 写入 {@link AnimationClip#events()}；
 * {@link AnimationPlayer} 在 {@link AnimationPlayer#update(float)} 推进时间越过关键帧时
 * <b>各触发一次</b>（含循环跨边界），不会每帧重复。
 *
 * <p>{@link AnimationPlayer#setTime(float)} 寻时只重定位「已触发」游标，不回放过去的事件。
 */
public final class AnimationEvent {
    /** 事件种类。 */
    public enum Kind {
        /** 通用特效（Blockbench {@code effect} 通道或未细分的 effects）。 */
        EFFECT,
        /** 粒子。 */
        PARTICLE,
        /** 音效。 */
        SOUND,
        /** 时间轴指令 / 特殊动作（Bedrock {@code timeline}、BB {@code timeline}/{@code instruction}）。 */
        INSTRUCTION;

        public static Kind parse(String raw) {
            if (raw == null || raw.isEmpty()) {
                return EFFECT;
            }
            String s = raw.trim().toLowerCase(Locale.ROOT);
            return switch (s) {
                case "particle", "particles", "particle_effect", "particle_effects" -> PARTICLE;
                case "sound", "sounds", "sound_effect", "sound_effects" -> SOUND;
                case "timeline", "instruction", "instructions", "action", "script", "command" -> INSTRUCTION;
                case "effect", "effects" -> EFFECT;
                default -> EFFECT;
            };
        }
    }

    private final float time;
    private final Kind kind;
    private final String id;
    private final String locator;
    private final String script;
    private final String data;

    public AnimationEvent(float time, Kind kind, String id) {
        this(time, kind, id, null, null, null);
    }

    public AnimationEvent(float time, Kind kind, String id, String locator, String script, String data) {
        this.time = Math.max(0.0F, time);
        this.kind = Objects.requireNonNullElse(kind, Kind.EFFECT);
        this.id = id == null ? "" : id;
        this.locator = locator == null ? "" : locator;
        this.script = script == null ? "" : script;
        this.data = data == null ? "" : data;
    }

    /** 触发时刻（秒，相对剪辑起点）。 */
    public float time() {
        return this.time;
    }

    public Kind kind() {
        return this.kind;
    }

    /**
     * 主标识：粒子/音效/特效短名或资源 id，或指令名。
     * 允许为空（例如只带 {@link #script()} 的 timeline）。
     */
    public String id() {
        return this.id;
    }

    /** 粒子挂点（locator），没有则为空串。 */
    public String locator() {
        return this.locator;
    }

    /** Molang / 指令脚本正文，没有则为空串。 */
    public String script() {
        return this.script;
    }

    /** 附加原始数据（未识别字段的兜底），没有则为空串。 */
    public String data() {
        return this.data;
    }

    public boolean hasLocator() {
        return !this.locator.isEmpty();
    }

    public boolean hasScript() {
        return !this.script.isEmpty();
    }

    @Override
    public String toString() {
        return "AnimationEvent{" + this.kind + "@" + this.time + "s id=" + this.id
                + (this.locator.isEmpty() ? "" : " loc=" + this.locator)
                + (this.script.isEmpty() ? "" : " script=" + this.script)
                + '}';
    }
}
