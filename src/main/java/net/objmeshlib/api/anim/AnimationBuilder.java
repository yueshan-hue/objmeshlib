package net.objmeshlib.api.anim;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.math.ObjMath;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 用代码拼一份 {@link AnimationResource}（不读 JSON / bbmodel）。
 *
 * <p>典型用法：
 * <pre>{@code
 * AnimationResource anim = AnimationBuilder.of(ObjMeshLib.id("mymod:anims/wave"), skeleton)
 *     .clip("wave", 1.0F, true, clip -> clip
 *         .bone("arm", track -> track
 *             .rotationEuler(0.0F, 0, 0, 0)
 *             .rotationEuler(0.5F, 0, 45, 0)
 *             .rotationEuler(1.0F, 0, 0, 0))
 *         .sound(0.25F, "minecraft:entity.player.attack.sweep")
 *         .instruction(0.5F, "hit_window"))
 *     .build();
 * instance.setAnimation(anim).play("wave");
 * }</pre>
 *
 * <p>也可以 {@link net.objmeshlib.api.ObjMeshLib#putAnimation} 登记后按 id 引用。
 */
public final class AnimationBuilder {
    private final ResourceLocation source;
    private final Skeleton skeleton;
    private final Map<String, AnimationClip> clips = new LinkedHashMap<>();

    private AnimationBuilder(ResourceLocation source, Skeleton skeleton) {
        this.source = Objects.requireNonNull(source, "source");
        this.skeleton = Objects.requireNonNull(skeleton, "skeleton");
    }

    public static AnimationBuilder of(ResourceLocation source, Skeleton skeleton) {
        return new AnimationBuilder(source, skeleton);
    }

    /** 追加一段命名剪辑；同名后写覆盖先写。 */
    public AnimationBuilder clip(String name, float durationSeconds, boolean loop, Consumer<ClipBuilder> config) {
        ClipBuilder b = new ClipBuilder(name, durationSeconds, loop);
        config.accept(b);
        this.clips.put(name, b.build());
        return this;
    }

    /** 追加一段命名剪辑，默认循环、速率 1。 */
    public AnimationBuilder clip(String name, float durationSeconds, Consumer<ClipBuilder> config) {
        return clip(name, durationSeconds, true, config);
    }

    public AnimationResource build() {
        return new AnimationResource(this.source, this.skeleton, this.clips);
    }

    public static final class ClipBuilder {
        private final String name;
        private final float durationSeconds;
        private final boolean loop;
        private float speed = 1.0F;
        private final List<BoneTrack> tracks = new ArrayList<>();
        private final List<AnimationEvent> events = new ArrayList<>();

        private ClipBuilder(String name, float durationSeconds, boolean loop) {
            this.name = name;
            this.durationSeconds = durationSeconds;
            this.loop = loop;
        }

        public ClipBuilder speed(float speed) {
            this.speed = speed;
            return this;
        }

        public ClipBuilder bone(String boneName, Consumer<TrackBuilder> config) {
            TrackBuilder t = new TrackBuilder(boneName);
            config.accept(t);
            this.tracks.add(t.build());
            return this;
        }

        /** 直接塞入已构好的轨道。 */
        public ClipBuilder track(BoneTrack track) {
            this.tracks.add(track);
            return this;
        }

        /** 挂一条时间轴事件（特殊动作 / 特效等）。 */
        public ClipBuilder event(AnimationEvent event) {
            this.events.add(Objects.requireNonNull(event, "event"));
            return this;
        }

        public ClipBuilder event(float time, AnimationEvent.Kind kind, String id) {
            return event(new AnimationEvent(time, kind, id));
        }

        public ClipBuilder effect(float time, String effectId) {
            return event(new AnimationEvent(time, AnimationEvent.Kind.EFFECT, effectId));
        }

        public ClipBuilder particle(float time, String particleId) {
            return particle(time, particleId, null);
        }

        public ClipBuilder particle(float time, String particleId, String locator) {
            return event(new AnimationEvent(time, AnimationEvent.Kind.PARTICLE, particleId, locator, null, null));
        }

        public ClipBuilder sound(float time, String soundId) {
            return event(new AnimationEvent(time, AnimationEvent.Kind.SOUND, soundId));
        }

        /** 特殊动作 / 时间轴指令。 */
        public ClipBuilder instruction(float time, String actionId) {
            return instruction(time, actionId, null);
        }

        public ClipBuilder instruction(float time, String actionId, String script) {
            return event(new AnimationEvent(time, AnimationEvent.Kind.INSTRUCTION, actionId, null, script, null));
        }

        private AnimationClip build() {
            List<AnimationEvent> sorted = new ArrayList<>(this.events);
            sorted.sort(Comparator.comparingDouble(AnimationEvent::time));
            return new AnimationClip(this.name, this.durationSeconds, this.loop, this.speed, this.tracks, sorted);
        }
    }

    public static final class TrackBuilder {
        private final String boneName;
        private final List<BoneTrack.VectorKey> positions = new ArrayList<>();
        private final List<BoneTrack.RotationKey> rotations = new ArrayList<>();
        private final List<BoneTrack.VectorKey> scales = new ArrayList<>();
        private final List<BoneTrack.VisibilityKey> visibilities = new ArrayList<>();
        private String rotationOrder = ObjMath.ORDER_XYZ;

        private TrackBuilder(String boneName) {
            this.boneName = boneName;
        }

        public TrackBuilder rotationOrder(String order) {
            this.rotationOrder = order == null ? ObjMath.ORDER_XYZ : order;
            return this;
        }

        public TrackBuilder position(float time, float x, float y, float z) {
            this.positions.add(new BoneTrack.VectorKey(time, new Vector3f(x, y, z)));
            return this;
        }

        public TrackBuilder position(float time, float x, float y, float z, BoneTrack.Interpolation interp) {
            this.positions.add(new BoneTrack.VectorKey(time, new Vector3f(x, y, z), interp));
            return this;
        }

        /** 欧拉角关键帧（度），按 {@link #rotationOrder} 转四元数，并保留欧拉以便线性插值。 */
        public TrackBuilder rotationEuler(float time, float xDeg, float yDeg, float zDeg) {
            return rotationEuler(time, xDeg, yDeg, zDeg, BoneTrack.Interpolation.LINEAR);
        }

        public TrackBuilder rotationEuler(float time, float xDeg, float yDeg, float zDeg, BoneTrack.Interpolation interp) {
            Quaternionf q = ObjMath.eulerDegreesToQuaternion(xDeg, yDeg, zDeg, this.rotationOrder);
            this.rotations.add(new BoneTrack.RotationKey(time, q, interp, new Vector3f(xDeg, yDeg, zDeg)));
            return this;
        }

        public TrackBuilder rotation(float time, Quaternionf quaternion) {
            this.rotations.add(new BoneTrack.RotationKey(time, new Quaternionf(quaternion)));
            return this;
        }

        public TrackBuilder scale(float time, float x, float y, float z) {
            this.scales.add(new BoneTrack.VectorKey(time, new Vector3f(x, y, z)));
            return this;
        }

        /** 部件显隐关键帧（默认 STEP）。 */
        public TrackBuilder visibility(float time, boolean visible) {
            this.visibilities.add(new BoneTrack.VisibilityKey(time, visible));
            return this;
        }

        public TrackBuilder visibility(float time, boolean visible, BoneTrack.Interpolation interp) {
            this.visibilities.add(new BoneTrack.VisibilityKey(time, visible, interp));
            return this;
        }

        private BoneTrack build() {
            return new BoneTrack(
                    this.boneName,
                    this.positions.toArray(BoneTrack.VectorKey[]::new),
                    this.rotations.toArray(BoneTrack.RotationKey[]::new),
                    this.scales.toArray(BoneTrack.VectorKey[]::new),
                    this.visibilities.toArray(BoneTrack.VisibilityKey[]::new),
                    this.rotationOrder);
        }
    }
}
