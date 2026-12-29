package net.objmeshlib.api.anim;

import java.util.List;

/**
 * 一段命名动画：时长 + 循环标记 + 若干骨骼轨道 + 可选时间轴事件。
 *
 * <p>时间单位统一为「秒」，与帧率解耦；JSON 里写 {@code frame} 的话由加载器按 {@code fps} 折算。
 */
public final class AnimationClip {
    private final String name;
    private final float durationSeconds;
    private final boolean loop;
    private final float speed;
    private final List<BoneTrack> tracks;
    private final List<AnimationEvent> events;

    public AnimationClip(String name, float durationSeconds, boolean loop, float speed, List<BoneTrack> tracks) {
        this(name, durationSeconds, loop, speed, tracks, List.of());
    }

    public AnimationClip(
            String name,
            float durationSeconds,
            boolean loop,
            float speed,
            List<BoneTrack> tracks,
            List<AnimationEvent> events
    ) {
        this.name = name;
        // 0 长度会让插值除零，钳到 1 tick 量级
        this.durationSeconds = Math.max(1.0E-4F, durationSeconds);
        this.loop = loop;
        this.speed = speed <= 0.0F ? 1.0F : speed;
        this.tracks = List.copyOf(tracks);
        this.events = events == null || events.isEmpty() ? List.of() : List.copyOf(events);
    }

    public String name() {
        return this.name;
    }

    /** 单遍播放秒数（未乘 speed）。 */
    public float durationSeconds() {
        return this.durationSeconds;
    }

    public boolean loop() {
        return this.loop;
    }

    /** JSON 里声明的播放速率倍率，与 {@link AnimationPlayer#setSpeed(float)} 相乘。 */
    public float speed() {
        return this.speed;
    }

    public List<BoneTrack> tracks() {
        return this.tracks;
    }

    /**
     * 时间轴事件（特效 / 粒子 / 音效 / 指令），按声明顺序；可能为空。
     * 播放时由 {@link AnimationPlayer} 在越过关键帧时刻各触发一次。
     */
    public List<AnimationEvent> events() {
        return this.events;
    }

    /** 复制并改名（登记别名 / 重名消解时保留轨道与事件）。 */
    public AnimationClip withName(String newName) {
        if (newName.equals(this.name)) {
            return this;
        }
        return new AnimationClip(newName, this.durationSeconds, this.loop, this.speed, this.tracks, this.events);
    }

    /**
     * 把本动画在给定时刻的姿态按权重混合进 {@code pose}。
     * 调用方负责先 {@link SkeletonPose#resetToBind()}（做淡入淡出时还要先叠加上一个动画）。
     *
     * @param time   秒，内部会按 loop / clamp 折算到有效区间
     * @param weight 0..1，1 表示完全采用本动画
     */
    public void apply(SkeletonPose pose, float time, float weight) {
        float t = resolveTime(time);
        for (BoneTrack track : this.tracks) {
            track.evaluate(t, pose, weight);
        }
    }

    /** 把任意时间映射到 [0, duration)（循环）或 [0, duration]（单次，超出即停在末帧）。 */
    public float resolveTime(float time) {
        float d = this.durationSeconds;
        if (Float.isNaN(time)) {
            return 0.0F;
        }
        if (this.loop) {
            float m = time % d;
            return m < 0.0F ? m + d : m;
        }
        return Math.clamp(time, 0.0F, d);
    }

    @Override
    public String toString() {
        return "Clip{" + this.name + ", " + this.durationSeconds + "s, loop=" + this.loop
                + ", tracks=" + this.tracks.size() + ", events=" + this.events.size() + '}';
    }
}
