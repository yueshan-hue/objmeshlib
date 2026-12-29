package net.objmeshlib.api.anim;

import net.objmeshlib.api.math.ObjMath;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 单个渲染实体的动画状态机：持有 {@link SkeletonPose}，推进时间，输出骨骼模型矩阵。
 *
 * <h2>典型用法</h2>
 * <pre>{@code
 * AnimationResource res = ObjMeshLib.meshes().animation(rl);   // 可为 null
 * AnimationPlayer player = AnimationPlayer.of(res);            // res 为 null 时退化为静态姿态
 * player.play("walk", 0.25F);                                  // 0.25 秒淡入
 * player.playOverlay("attack", 0.05F);                         // 叠加攻击层（覆盖层）
 * player.onFinished((p, clip, layer) -> { });
 * player.onEvent((p, event, layer) -> { });                    // 特效 / 指令关键帧
 * AttackActions.of(player).define("swing", "attack_swing").play("swing");
 * // 每帧：
 * player.update(partialTickDeltaSeconds);
 * Matrix4f m = player.modelMatrix("arm", scratch);             // 交给渲染器
 * }</pre>
 *
 * <p>没有 Geckolib 依赖：全部是 JOML + 本库 {@link ObjMath} 的纯数学。
 *
 * <h2>多层叠加</h2>
 * 播放器维护 base 与 overlay 两条剪辑。每帧先求 base（含淡入淡出），再把 overlay
 * 盖到同一姿态上：overlay 写到的骨骼通道被覆盖，未写到的骨骼保留 base——
 * 这就是「待机 + 攻击」可叠加的语义。默认是覆盖层（override）；
 * additive 模式见 {@link #setOverlayAdditive(boolean)}。
 *
 * <h2>时间轴事件</h2>
 * 剪辑上的 {@link AnimationEvent} 在 {@link #update(float)} 推进时间越过关键帧时各触发一次
 * （循环剪辑按周期重复；overlay 层独立计算）。{@link #setTime(float)} 寻时只重定位游标、
 * <b>不</b>回放已经越过的事件。
 */
public final class AnimationPlayer {
    /** 完成回调 / 事件回调所在的层。 */
    public enum Layer {
        BASE,
        OVERLAY
    }

    /**
     * 单次（非循环）剪辑播完时的监听。
     *
     * <p>{@code clipName} 是刚播完的剪辑名；{@code layer} 标明是 base 还是 overlay。
     * 回调在 {@link #update} 里同步触发，请勿在回调里做重 IO。
     */
    @FunctionalInterface
    public interface CompletionListener {
        void onFinished(AnimationPlayer player, String clipName, Layer layer);
    }

    /**
     * 时间轴事件（特效 / 粒子 / 音效 / 指令）监听。
     * 在 {@link #update} 里同步触发；请勿在回调里做重 IO。
     */
    @FunctionalInterface
    public interface EventListener {
        void onEvent(AnimationPlayer player, AnimationEvent event, Layer layer);
    }

    @Nullable
    private final AnimationResource resource;
    private final Skeleton skeleton;
    private final SkeletonPose pose;
    private final SkeletonPose interpolated;
    /** additive 叠加用的临时姿态，避免每帧分配。 */
    private final SkeletonPose additiveScratch;

    @Nullable
    private AnimationClip current;
    @Nullable
    private AnimationClip previous;
    private float time;
    private float lastFrameTime;
    private float previousTime;
    private float fadeElapsed;
    private float fadeLength;
    private float speed = 1.0F;
    private boolean paused = false;
    private boolean finished = false;
    private boolean completionFired = false;
    /** 事件扫描游标（绝对时间）；{@code < 0} 表示本轮播放尚未扫过，下一次 update 会包含 time=0 的事件。 */
    private float baseEventCursor = -1.0F;

    @Nullable
    private AnimationClip overlay;
    @Nullable
    private AnimationClip overlayPrevious;
    private float overlayTime;
    private float overlayLastFrameTime;
    private float overlayPreviousTime;
    private float overlayFadeElapsed;
    private float overlayFadeLength;
    private boolean overlayFinished = false;
    private boolean overlayCompletionFired = false;
    private boolean overlayAdditive = false;
    private float overlayEventCursor = -1.0F;

    @Nullable
    private CompletionListener completionListener;
    private final List<CompletionListener> extraCompletionListeners = new ArrayList<>(1);
    @Nullable
    private EventListener eventListener;
    private final List<EventListener> extraEventListeners = new ArrayList<>(1);
    @Nullable
    private AttackActions attackActions;

    public AnimationPlayer(AnimationResource resource) {
        this.resource = resource;
        this.skeleton = resource.skeleton();
        this.pose = this.skeleton.newPose();
        this.interpolated = this.skeleton.newPose();
        this.additiveScratch = this.skeleton.newPose();
    }

    private AnimationPlayer(Skeleton skeleton) {
        this.resource = null;
        this.skeleton = skeleton;
        this.pose = this.skeleton.newPose();
        this.interpolated = this.skeleton.newPose();
        this.additiveScratch = this.skeleton.newPose();
    }

    public static AnimationPlayer inert() {
        return new AnimationPlayer(Skeleton.builder().bone("root", null).build());
    }

    public static AnimationPlayer of(@Nullable AnimationResource resource) {
        return resource == null ? inert() : resource.createPlayer();
    }

    public Skeleton skeleton() {
        return this.skeleton;
    }

    public SkeletonPose pose() {
        return this.pose;
    }

    @Nullable
    public String currentClipName() {
        return this.current == null ? null : this.current.name();
    }

    @Nullable
    public String overlayClipName() {
        return this.overlay == null ? null : this.overlay.name();
    }

    public boolean isPlaying() {
        return this.current != null && !this.finished && !this.paused;
    }

    public boolean isOverlayPlaying() {
        return this.overlay != null && !this.overlayFinished && !this.paused;
    }

    public boolean isFinished() {
        return this.finished;
    }

    public boolean isOverlayFinished() {
        return this.overlayFinished || this.overlay == null;
    }

    public void pause() {
        this.paused = true;
    }

    public void resume() {
        this.paused = false;
    }

    public boolean isPaused() {
        return this.paused;
    }

    public AnimationPlayer setSpeed(float speed) {
        this.speed = speed <= 0.0F ? 1.0F : speed;
        return this;
    }

    public float speed() {
        return this.speed;
    }

    public AnimationPlayer onFinished(@Nullable CompletionListener listener) {
        this.completionListener = listener;
        return this;
    }

    /** 兼容只关心剪辑名的写法。 */
    public AnimationPlayer onFinished(@Nullable Consumer<String> listener) {
        this.completionListener = listener == null ? null : (p, clip, layer) -> listener.accept(clip);
        return this;
    }

    /**
     * 额外完成监听（不替换 {@link #onFinished}）。{@link AttackActions} 用它接招，避免挤掉调用方回调。
     */
    public AnimationPlayer addCompletionListener(CompletionListener listener) {
        if (listener != null) {
            this.extraCompletionListeners.add(listener);
        }
        return this;
    }

    public AnimationPlayer removeCompletionListener(CompletionListener listener) {
        this.extraCompletionListeners.remove(listener);
        return this;
    }

    /** 设置主时间轴事件监听（特效 / 指令等）。 */
    public AnimationPlayer onEvent(@Nullable EventListener listener) {
        this.eventListener = listener;
        return this;
    }

    public AnimationPlayer addEventListener(EventListener listener) {
        if (listener != null) {
            this.extraEventListeners.add(listener);
        }
        return this;
    }

    public AnimationPlayer removeEventListener(EventListener listener) {
        this.extraEventListeners.remove(listener);
        return this;
    }

    /**
     * 攻击方式接入（惰性创建，同一播放器复用同一实例）。
     * @see AttackActions
     */
    public AttackActions attacks() {
        if (this.attackActions == null) {
            this.attackActions = AttackActions.of(this);
        }
        return this.attackActions;
    }

    /**
     * overlay 混合模式。
     *
     * @param additive {@code false}（默认）= 覆盖层；{@code true} = 相对绑定姿态的增量叠加
     */
    public AnimationPlayer setOverlayAdditive(boolean additive) {
        this.overlayAdditive = additive;
        return this;
    }

    public boolean isOverlayAdditive() {
        return this.overlayAdditive;
    }

    public float time() {
        return this.time;
    }

    public float overlayTime() {
        return this.overlayTime;
    }

    /**
     * 寻时到指定秒数。只重定位姿态与事件游标，<b>不</b>回放游标之前的时间轴事件。
     */
    public void setTime(float seconds) {
        this.time = seconds;
        this.lastFrameTime = seconds;
        this.baseEventCursor = seconds;
        this.previous = null;
        this.fadeLength = 0.0F;
        if (this.current != null && seconds < this.current.durationSeconds()) {
            this.finished = false;
            this.completionFired = false;
        }
        evaluateInto(this.pose);
    }

    public void play(@Nullable String clipName) {
        play(clipName, 0.0F);
    }

    public void play(@Nullable String clipName, float fadeSeconds) {
        AnimationClip next = clipName == null || this.resource == null ? null : this.resource.clip(clipName);
        if (next == this.current) {
            if (this.finished) {
                this.time = 0.0F;
                this.lastFrameTime = 0.0F;
                this.previous = null;
                this.fadeLength = 0.0F;
                this.fadeElapsed = 0.0F;
                this.finished = false;
                this.completionFired = false;
                this.baseEventCursor = -1.0F;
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
        this.completionFired = false;
        this.baseEventCursor = -1.0F;
    }

    public void playOverlay(@Nullable String clipName) {
        playOverlay(clipName, 0.0F);
    }

    public void playOverlay(@Nullable String clipName, float fadeSeconds) {
        AnimationClip next = clipName == null || this.resource == null ? null : this.resource.clip(clipName);
        if (next == this.overlay) {
            if (this.overlayFinished && next != null) {
                this.overlayTime = 0.0F;
                this.overlayLastFrameTime = 0.0F;
                this.overlayPrevious = null;
                this.overlayFadeLength = 0.0F;
                this.overlayFadeElapsed = 0.0F;
                this.overlayFinished = false;
                this.overlayCompletionFired = false;
                this.overlayEventCursor = -1.0F;
            }
            return;
        }
        this.overlayPrevious = this.overlay;
        this.overlayPreviousTime = this.overlayTime;
        this.overlay = next;
        this.overlayTime = 0.0F;
        this.overlayLastFrameTime = 0.0F;
        this.overlayFadeLength = Math.max(0.0F, fadeSeconds);
        this.overlayFadeElapsed = 0.0F;
        this.overlayFinished = false;
        this.overlayCompletionFired = false;
        this.overlayEventCursor = -1.0F;
    }

    public void stop() {
        this.current = null;
        this.previous = null;
        this.time = 0.0F;
        this.lastFrameTime = 0.0F;
        this.fadeLength = 0.0F;
        this.finished = false;
        this.completionFired = false;
        this.baseEventCursor = -1.0F;
        evaluateInto(this.pose);
    }

    public void stopOverlay() {
        this.overlay = null;
        this.overlayPrevious = null;
        this.overlayTime = 0.0F;
        this.overlayLastFrameTime = 0.0F;
        this.overlayFadeLength = 0.0F;
        this.overlayFinished = false;
        this.overlayCompletionFired = false;
        this.overlayEventCursor = -1.0F;
        evaluateInto(this.pose);
    }

    public Set<String> clipNames() {
        return this.resource == null ? Set.of() : this.resource.clipNames();
    }

    public Map<String, AnimationClip> clips() {
        return this.resource == null ? Map.of() : this.resource.clips();
    }

    public void update(float deltaSeconds) {
        if (this.paused) {
            return;
        }
        advanceBase(deltaSeconds);
        advanceOverlay(deltaSeconds);
        evaluateInto(this.pose);
    }

    private void advanceBase(float deltaSeconds) {
        if (this.finished) {
            return;
        }
        this.lastFrameTime = this.time;
        if (this.current != null) {
            this.time += deltaSeconds * this.speed * this.current.speed();
            if (!this.current.loop() && this.time >= this.current.durationSeconds()) {
                this.time = this.current.durationSeconds();
                this.lastFrameTime = this.time;
                this.previous = null;
                this.fadeLength = 0.0F;
                this.finished = true;
                fireEvents(this.current, this.baseEventCursor, this.time, Layer.BASE);
                this.baseEventCursor = this.time;
                fireCompletion(this.current.name(), Layer.BASE);
            } else {
                fireEvents(this.current, this.baseEventCursor, this.time, Layer.BASE);
                this.baseEventCursor = this.time;
            }
        }
        if (this.fadeLength > 0.0F) {
            this.fadeElapsed = Math.min(this.fadeLength, this.fadeElapsed + deltaSeconds);
            if (this.fadeElapsed >= this.fadeLength) {
                this.previous = null;
            }
        }
    }

    private void advanceOverlay(float deltaSeconds) {
        if (this.overlay == null && this.overlayPrevious == null) {
            return;
        }
        if (this.overlayFinished) {
            return;
        }
        this.overlayLastFrameTime = this.overlayTime;
        if (this.overlay != null) {
            this.overlayTime += deltaSeconds * this.speed * this.overlay.speed();
            if (!this.overlay.loop() && this.overlayTime >= this.overlay.durationSeconds()) {
                this.overlayTime = this.overlay.durationSeconds();
                this.overlayLastFrameTime = this.overlayTime;
                this.overlayPrevious = null;
                this.overlayFadeLength = 0.0F;
                this.overlayFinished = true;
                fireEvents(this.overlay, this.overlayEventCursor, this.overlayTime, Layer.OVERLAY);
                this.overlayEventCursor = this.overlayTime;
                fireCompletion(this.overlay.name(), Layer.OVERLAY);
            } else {
                fireEvents(this.overlay, this.overlayEventCursor, this.overlayTime, Layer.OVERLAY);
                this.overlayEventCursor = this.overlayTime;
            }
        }
        if (this.overlayFadeLength > 0.0F) {
            this.overlayFadeElapsed = Math.min(this.overlayFadeLength, this.overlayFadeElapsed + deltaSeconds);
            if (this.overlayFadeElapsed >= this.overlayFadeLength) {
                this.overlayPrevious = null;
            }
        }
    }

    private void fireEvents(AnimationClip clip, float prevCursor, float currAbs, Layer layer) {
        List<AnimationEvent> events = clip.events();
        if (events.isEmpty()) {
            return;
        }
        float prev = prevCursor < 0.0F ? -1.0E-6F : prevCursor;
        if (currAbs <= prev) {
            return;
        }
        if (!clip.loop()) {
            emitInAbsoluteRange(events, prev, currAbs, 0.0F, layer);
            return;
        }
        float dur = clip.durationSeconds();
        if (dur <= 0.0F) {
            return;
        }
        int k0 = Math.max(0, (int) Math.floor(prev / dur) - 1);
        int k1 = (int) Math.floor(currAbs / dur) + 1;
        for (int k = k0; k <= k1; k++) {
            emitInAbsoluteRange(events, prev, currAbs, k * dur, layer);
        }
    }

    private void emitInAbsoluteRange(List<AnimationEvent> events, float prev, float curr, float periodOffset, Layer layer) {
        for (int i = 0, n = events.size(); i < n; i++) {
            AnimationEvent event = events.get(i);
            float abs = event.time() + periodOffset;
            if (abs > prev && abs <= curr) {
                emitEvent(event, layer);
            }
        }
    }

    private void emitEvent(AnimationEvent event, Layer layer) {
        EventListener primary = this.eventListener;
        if (primary != null) {
            primary.onEvent(this, event, layer);
        }
        for (int i = 0, n = this.extraEventListeners.size(); i < n; i++) {
            this.extraEventListeners.get(i).onEvent(this, event, layer);
        }
    }

    private void fireCompletion(String clipName, Layer layer) {
        if (layer == Layer.BASE) {
            if (this.completionFired) {
                return;
            }
            this.completionFired = true;
        } else {
            if (this.overlayCompletionFired) {
                return;
            }
            this.overlayCompletionFired = true;
        }
        CompletionListener listener = this.completionListener;
        if (listener != null) {
            listener.onFinished(this, clipName, layer);
        }
        for (int i = 0, n = this.extraCompletionListeners.size(); i < n; i++) {
            this.extraCompletionListeners.get(i).onFinished(this, clipName, layer);
        }
    }

    public SkeletonPose poseInterpolated(float partial) {
        if (this.current == null && this.previous == null
                && this.overlay == null && this.overlayPrevious == null) {
            return this.pose;
        }
        this.interpolated.resetToBind();
        float baseTime = ObjMath.lerp(this.lastFrameTime, this.time, partial);
        if (this.previous != null && this.fadeLength > 0.0F) {
            float w = 1.0F - this.fadeElapsed / this.fadeLength;
            this.previous.apply(this.interpolated, this.previousTime, w);
        }
        if (this.current != null) {
            float w = this.fadeLength <= 0.0F || this.previous == null
                    ? 1.0F
                    : Math.clamp(this.fadeElapsed / this.fadeLength, 0.0F, 1.0F);
            this.current.apply(this.interpolated, baseTime, w);
        }
        float overlaySample = ObjMath.lerp(this.overlayLastFrameTime, this.overlayTime, partial);
        applyOverlayLayer(this.interpolated, overlaySample);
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
            float w = this.fadeLength <= 0.0F || this.previous == null
                    ? 1.0F
                    : Math.clamp(this.fadeElapsed / this.fadeLength, 0.0F, 1.0F);
            this.current.apply(target, this.time, w);
        }
        applyOverlayLayer(target, this.overlayTime);
        target.update();
    }

    private void applyOverlayLayer(SkeletonPose target, float sampleTime) {
        if (this.overlay == null && this.overlayPrevious == null) {
            return;
        }
        float weight = 1.0F;
        if (this.overlayPrevious != null && this.overlayFadeLength > 0.0F) {
            float wPrev = 1.0F - this.overlayFadeElapsed / this.overlayFadeLength;
            if (this.overlayAdditive) {
                applyAdditive(this.overlayPrevious, target, this.overlayPreviousTime, wPrev);
            } else {
                this.overlayPrevious.apply(target, this.overlayPreviousTime, wPrev);
            }
            weight = Math.clamp(this.overlayFadeElapsed / this.overlayFadeLength, 0.0F, 1.0F);
        }
        if (this.overlay != null) {
            if (this.overlayAdditive) {
                applyAdditive(this.overlay, target, sampleTime, weight);
            } else {
                this.overlay.apply(target, sampleTime, weight);
            }
        }
    }

    private void applyAdditive(AnimationClip clip, SkeletonPose target, float time, float weight) {
        if (weight <= 0.0F) {
            return;
        }
        this.additiveScratch.resetToBind();
        clip.apply(this.additiveScratch, time, 1.0F);
        // 不调用 update：只要局部 TRS
        int n = this.skeleton.boneCount();
        for (int bone = 0; bone < n; bone++) {
            Vector3f bindT = this.skeleton.bindTranslation(bone);
            Vector3f clipT = this.additiveScratch.translation(bone);
            Vector3f curT = target.translation(bone);
            curT.add(
                    (clipT.x - bindT.x) * weight,
                    (clipT.y - bindT.y) * weight,
                    (clipT.z - bindT.z) * weight);

            Quaternionf bindR = this.skeleton.bindRotation(bone);
            Quaternionf clipR = this.additiveScratch.rotation(bone);
            Quaternionf invBind = new Quaternionf(bindR).conjugate();
            Quaternionf delta = new Quaternionf(invBind).mul(clipR);
            Quaternionf curR = target.rotation(bone);
            Quaternionf added = new Quaternionf(curR).mul(delta);
            if (weight >= 1.0F) {
                curR.set(added);
            } else {
                ObjMath.nlerp(curR, added, weight, curR);
            }

            Vector3f bindS = this.skeleton.bindScale(bone);
            Vector3f clipS = this.additiveScratch.scale(bone);
            Vector3f curS = target.scale(bone);
            float sx = bindS.x == 0.0F ? 1.0F : clipS.x / bindS.x;
            float sy = bindS.y == 0.0F ? 1.0F : clipS.y / bindS.y;
            float sz = bindS.z == 0.0F ? 1.0F : clipS.z / bindS.z;
            curS.mul(
                    1.0F + (sx - 1.0F) * weight,
                    1.0F + (sy - 1.0F) * weight,
                    1.0F + (sz - 1.0F) * weight);
        }
        target.markDirty();
    }

    public Matrix4f modelMatrix(String boneName, Matrix4f dest) {
        return this.pose.modelMatrix(boneName, dest);
    }

    public Matrix4f modelMatrix(String boneName, float partial, Matrix4f dest) {
        return poseInterpolated(partial).modelMatrix(boneName, dest);
    }
}
