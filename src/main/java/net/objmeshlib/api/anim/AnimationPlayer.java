package net.objmeshlib.api.anim;

import net.objmeshlib.api.math.ObjMath;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.Map;
import java.util.Set;

/**
 * 单个渲染实体的动画状态机：持有 {@link SkeletonPose}，推进时间，输出骨骼模型矩阵。
 *
 * <h2>典型用法</h2>
 * <pre>{@code
 * AnimationResource res = ObjMeshLib.meshes().animation(rl);   // 可为 null
 * AnimationPlayer player = AnimationPlayer.of(res);            // res 为 null 时退化为静态姿态
 * player.play("walk", 0.25F);                                  // 0.25 秒淡入
 * // 每帧：
 * player.update(partialTickDeltaSeconds);
 * Matrix4f m = player.modelMatrix("arm", scratch);             // 交给渲染器
 * }</pre>
 *
 * <p>没有 Geckolib 依赖：全部是 JOML + 本库 {@link ObjMath} 的纯数学。
 */
public final class AnimationPlayer {
    @Nullable
    private final AnimationResource resource;
    private final Skeleton skeleton;
    private final SkeletonPose pose;
    private final SkeletonPose interpolated;

    @Nullable
    private AnimationClip current;
    @Nullable
    private AnimationClip previous;
    private float time;
    /**
     * 上一次 {@link #update} 时的时间，只用于帧内插值（「上一帧姿态」）。
     * 不能用 {@link #previousTime} 顶替：那是剪辑切换时刻，拿它当插值起点会让
     * 帧内比例把时间轴拉回切换前（严重时每一刻都往回跳一次）。
     */
    private float lastFrameTime;
    private float previousTime;
    private float fadeElapsed;
    private float fadeLength;
    private float speed = 1.0F;
    private boolean paused = false;
    /** 单次（非循环）动画已播完：时间钉在末帧、姿态保留，直到 {@link #play} 或 {@link #stop}。 */
    private boolean finished = false;

    public AnimationPlayer(AnimationResource resource) {
        this.resource = resource;
        this.skeleton = resource.skeleton();
        this.pose = this.skeleton.newPose();
        this.interpolated = this.skeleton.newPose();
    }

    private AnimationPlayer(Skeleton skeleton) {
        this.resource = null;
        this.skeleton = skeleton;
        this.pose = skeleton.newPose();
        this.interpolated = skeleton.newPose();
    }

    /** 资源缺失时的安全构造：只有一根 root 骨骼，永远输出单位变换。 */
    public static AnimationPlayer inert() {
        return new AnimationPlayer(Skeleton.SINGLE_ROOT);
    }

    /** 由动画资源创建；{@code resource} 为 null 时返回惰性播放器。 */
    public static AnimationPlayer of(@Nullable AnimationResource resource) {
        return resource == null ? inert() : resource.createPlayer();
    }

    public Skeleton skeleton() {
        return this.skeleton;
    }

    public SkeletonPose pose() {
        return this.pose;
    }

    /** 当前动画名，未播放返回 null。 */
    @Nullable
    public String currentClipName() {
        return this.current == null ? null : this.current.name();
    }

    /** 是否还在推进（单次动画播完后为 {@code false}，但姿态仍停在末帧）。 */
    public boolean isPlaying() {
        return this.current != null && !this.finished;
    }

    /** 单次动画是否已播完并定格在末帧。 */
    public boolean isFinished() {
        return this.finished;
    }

    public void pause() {
        this.paused = true;
        this.lastFrameTime = this.time;   // 冻结后不再拿上一帧姿态做插值
    }

    public void resume() {
        this.paused = false;
    }

    public boolean isPaused() {
        return this.paused;
    }

    /** 全局速率倍率（与动画自身 speed 相乘），调试 UI 用它做慢放。 */
    public AnimationPlayer setSpeed(float speed) {
        this.speed = speed;
        return this;
    }

    public float speed() {
        return this.speed;
    }

    /** 当前时间（秒），调试 UI 可读取。 */
    public float time() {
        return this.time;
    }

    /** 直接跳帧，用于调试 UI 拖动时间轴。 */
    public void setTime(float seconds) {
        this.time = seconds;
        this.lastFrameTime = seconds;
        this.previous = null;
        this.fadeLength = 0.0F;
        if (this.current != null && seconds < this.current.durationSeconds()) {
            // 时间轴拖回末帧之前：重新视为播放中，下次 update 继续推进
            this.finished = false;
        }
        evaluateInto(this.pose);
    }

    /** 立即切到某个动画（不做淡入）。 */
    public void play(@Nullable String clipName) {
        play(clipName, 0.0F);
    }

    /**
     * 切换动画。
     *
     * @param clipName    动画名；{@code null} 或不存在则停止播放（回到绑定姿态）
     * @param fadeSeconds 淡入时长，0 表示硬切
     */
    public void play(@Nullable String clipName, float fadeSeconds) {
        AnimationClip next = clipName == null || this.resource == null ? null : this.resource.clip(clipName);
        if (next == this.current) {
            if (this.finished) {
                // 重播同一个已播完的剪辑：回到 0 秒重新开始
                this.time = 0.0F;
                this.lastFrameTime = 0.0F;
                this.previous = null;
                this.fadeLength = 0.0F;
                this.fadeElapsed = 0.0F;
                this.finished = false;
            }
            return;
        }
        this.previous = this.current;
        this.previousTime = this.time;
        this.current = next;
        this.time = 0.0F;
        this.lastFrameTime = 0.0F;
        this.fadeLength = Math.max(0.0F, fadeSeconds);
        this.fadeElapsed = 0.0F;
        this.finished = false;
    }

    /** 停止播放并回到绑定姿态。 */
    public void stop() {
        this.current = null;
        this.previous = null;
        this.time = 0.0F;
        this.lastFrameTime = 0.0F;
        this.fadeLength = 0.0F;
        this.finished = false;
        this.pose.resetToBind();
    }

    /** 可用动画名集合（无资源时为空）。 */
    public Set<String> clipNames() {
        return this.resource == null ? Set.of() : this.resource.clipNames();
    }

    public Map<String, AnimationClip> clips() {
        return this.resource == null ? Map.of() : this.resource.clips();
    }

    /**
     * 推进动画。
     *
     * @param deltaSeconds 距上一帧的秒数（例如 {@code partialTick * frameTime} 或 1/20）
     */
    public void update(float deltaSeconds) {
        if (this.paused || this.finished) {
            return;
        }
        this.lastFrameTime = this.time;
        if (this.current != null) {
            this.time += deltaSeconds * this.speed * this.current.speed();
            if (!this.current.loop() && this.time >= this.current.durationSeconds()) {
                // 单次动画播放完毕：时间钉在末帧并保留 current，姿态因此定格在最后一帧
                // （blockbench 的 "once" / "hold" 就是这个语义）
                this.time = this.current.durationSeconds();
                this.lastFrameTime = this.time;
                this.previous = null;
                this.fadeLength = 0.0F;
                this.finished = true;
            }
        }
        if (this.fadeLength > 0.0F) {
            this.fadeElapsed = Math.min(this.fadeLength, this.fadeElapsed + deltaSeconds);
            if (this.fadeElapsed >= this.fadeLength) {
                this.previous = null;
            }
        }
        evaluateInto(this.pose);
    }

    /**
     * 供渲染使用：按 {@code partial}（0..1，本帧内插值比例）混合上一帧与当前帧姿态。
     * 高帧率下动画才不会被量化到 tick。
     */
    public SkeletonPose poseInterpolated(float partial) {
        if (this.current == null && this.previous == null) {
            return this.pose;
        }
        this.interpolated.resetToBind();
        if (this.previous != null) {
            float w = this.fadeLength <= 0.0F ? 0.0F : 1.0F - this.fadeElapsed / this.fadeLength;
            this.previous.apply(this.interpolated, ObjMath.lerp(this.previousTime, this.time, partial), w);
        }
        if (this.current != null) {
            float w = this.fadeLength <= 0.0F ? 1.0F : Math.min(1.0F, this.fadeElapsed / this.fadeLength);
            this.current.apply(this.interpolated, ObjMath.lerp(this.lastFrameTime, this.time, partial), w);
        }
        this.interpolated.update();
        return this.interpolated;
    }

    private void evaluateInto(SkeletonPose target) {
        target.resetToBind();
        if (this.previous != null && this.fadeLength > 0.0F) {
            float w = 1.0F - this.fadeElapsed / this.fadeLength;
            this.previous.apply(target, this.previousTime, w);
        }
        if (this.current != null) {
            float w = this.fadeLength <= 0.0F || this.previous == null ? 1.0F : this.fadeElapsed / this.fadeLength;
            this.current.apply(target, this.time, Math.clamp(w, 0.0F, 1.0F));
        }
        target.update();
    }

    /**
     * 骨骼模型矩阵（当前姿态，已乘 inverse bind）。
     * 骨骼不存在时返回单位阵，保证调用方永远拿到可用矩阵。
     */
    public Matrix4f modelMatrix(String boneName, Matrix4f dest) {
        return this.pose.modelMatrix(boneName, dest);
    }

    /** 带帧内插值的版本，物品 / 实体渲染推荐用这个。 */
    public Matrix4f modelMatrix(String boneName, float partial, Matrix4f dest) {
        return poseInterpolated(partial).modelMatrix(boneName, dest);
    }
}
