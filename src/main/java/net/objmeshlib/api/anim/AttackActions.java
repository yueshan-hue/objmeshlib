package net.objmeshlib.api.anim;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;

/**
 * 攻击方式接入：把命名攻击样式映射到剪辑，默认以 overlay 叠在待机上播放，
 * 并可在当前攻击结束后自动接下一招。
 *
 * <p><b>不做</b>伤害、命中判定、碰撞箱或实体战斗逻辑——只负责动画层的攻击动作编排。
 * 底层仍走 {@link AnimationPlayer#playOverlay(String, float)} 与完成回调。
 *
 * <pre>{@code
 * AttackActions attacks = AttackActions.of(player)
 *     .define("swing", "attack_swing")
 *     .define("thrust", "attack_thrust", 0.05F);
 * player.play("idle");
 * attacks.play("swing");
 * attacks.chain("thrust"); // swing 的 overlay 结束后自动 thrust
 * }</pre>
 */
public final class AttackActions {
    private final AnimationPlayer player;
    private final Map<String, Binding> styles = new LinkedHashMap<>();
    private final Queue<String> queue = new ArrayDeque<>();
    private boolean hooked = false;
    @Nullable
    private String currentStyle;
    private float defaultFade = 0.0F;

    private AttackActions(AnimationPlayer player) {
        this.player = Objects.requireNonNull(player, "player");
    }

    public static AttackActions of(AnimationPlayer player) {
        return new AttackActions(player);
    }

    private record Binding(String clipName, float fadeSeconds) {}

    /** 声明样式 → 剪辑名；淡入用 {@link #defaultFade(float)}。 */
    public AttackActions define(String style, String clipName) {
        return define(style, clipName, Float.NaN);
    }

    /**
     * @param fadeSeconds 该样式专用淡入；{@link Float#NaN} 表示用 {@link #defaultFade(float)}
     */
    public AttackActions define(String style, String clipName, float fadeSeconds) {
        Objects.requireNonNull(style, "style");
        Objects.requireNonNull(clipName, "clipName");
        this.styles.put(style, new Binding(clipName, fadeSeconds));
        return this;
    }

    public AttackActions defaultFade(float fadeSeconds) {
        this.defaultFade = Math.max(0.0F, fadeSeconds);
        return this;
    }

    /** 已声明的样式 → 剪辑（只读）。 */
    public Map<String, String> styles() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Binding> e : this.styles.entrySet()) {
            out.put(e.getKey(), e.getValue().clipName());
        }
        return Collections.unmodifiableMap(out);
    }

    /** 立刻以 overlay 播放该攻击样式；未知样式时按「样式名 == 剪辑名」回退。 */
    public void play(String style) {
        play(style, Float.NaN);
    }

    public void play(String style, float fadeSeconds) {
        Objects.requireNonNull(style, "style");
        ensureHooked();
        this.queue.clear();
        startStyle(style, fadeSeconds);
    }

    /** 当前攻击 overlay 结束后自动接招；可连续 {@code chain} 多招。 */
    public AttackActions chain(String style) {
        Objects.requireNonNull(style, "style");
        ensureHooked();
        if (this.currentStyle == null && !this.player.isOverlayPlaying()) {
            startStyle(style, Float.NaN);
        } else {
            this.queue.add(style);
        }
        return this;
    }

    public AttackActions chain(String... styles) {
        if (styles != null) {
            for (String s : styles) {
                if (s != null) {
                    chain(s);
                }
            }
        }
        return this;
    }

    public void clearQueue() {
        this.queue.clear();
    }

    public boolean isAttacking() {
        return this.currentStyle != null && this.player.isOverlayPlaying();
    }

    @Nullable
    public String currentStyle() {
        return this.currentStyle;
    }

    public int queuedCount() {
        return this.queue.size();
    }

    public AnimationPlayer player() {
        return this.player;
    }

    private void ensureHooked() {
        if (this.hooked) {
            return;
        }
        this.hooked = true;
        this.player.addCompletionListener((p, clipName, layer) -> {
            if (layer != AnimationPlayer.Layer.OVERLAY) {
                return;
            }
            String finishedStyle = this.currentStyle;
            this.currentStyle = null;
            if (finishedStyle == null) {
                return;
            }
            String next = this.queue.poll();
            if (next != null) {
                startStyle(next, Float.NaN);
            }
        });
    }

    private void startStyle(String style, float fadeOverride) {
        Binding binding = this.styles.get(style);
        String clip = binding != null ? binding.clipName() : style;
        float fade = !Float.isNaN(fadeOverride)
                ? Math.max(0.0F, fadeOverride)
                : (binding != null && !Float.isNaN(binding.fadeSeconds())
                ? Math.max(0.0F, binding.fadeSeconds())
                : this.defaultFade);
        this.currentStyle = style;
        this.player.playOverlay(clip, fade);
    }
}
