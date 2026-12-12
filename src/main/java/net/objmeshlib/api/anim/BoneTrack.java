package net.objmeshlib.api.anim;

import net.objmeshlib.api.math.ObjMath;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 单根骨骼的动画轨道：平移 / 旋转 / 缩放三组关键帧，任一组可为空。
 *
 * <p>插值语义（对应 {@link Interpolation}）：
 * <ul>
 *     <li>{@code LINEAR}：平移、缩放按分量线性插值；旋转按 nlerp（带短弧修正的归一化线性插值）。</li>
 *     <li>{@code STEP}：直接取区间起始关键帧的值。</li>
 *     <li>{@code SLERP}：仅旋转轨道有效，球面匀速插值。</li>
 * </ul>
 * 关键帧必须按 {@code time} 升序，由 {@code AnimationJsonLoader} 在解析时排序保证。
 */
public final class BoneTrack {
    /** 关键帧插值方式。 */
    public enum Interpolation {
        LINEAR,
        STEP,
        SLERP;

        /** 宽松解析：大小写、下划线、连字符均可；无法识别时回退 {@link #LINEAR}。 */
        public static Interpolation parse(@Nullable String raw) {
            if (raw == null) {
                return LINEAR;
            }
            String s = raw.trim().toLowerCase(java.util.Locale.ROOT).replace("-", "_");
            return switch (s) {
                case "step", "constant", "nearest" -> STEP;
                case "slerp" -> SLERP;
                default -> LINEAR;
            };
        }
    }

    /** 平移 / 缩放关键帧。 */
    public record VectorKey(float time, Vector3f value, Interpolation interpolation) {
        public VectorKey(float time, Vector3f value) {
            this(time, value, Interpolation.LINEAR);
        }
    }

    /** 旋转关键帧（内部统一存四元数，欧拉角在解析阶段就转换掉）。 */
    public record RotationKey(float time, Quaternionf value, Interpolation interpolation) {
        public RotationKey(float time, Quaternionf value) {
            this(time, value, Interpolation.LINEAR);
        }
    }

    private final String boneName;
    private final VectorKey[] positionKeys;
    private final RotationKey[] rotationKeys;
    private final VectorKey[] scaleKeys;

    public BoneTrack(String boneName, VectorKey[] positionKeys, RotationKey[] rotationKeys, VectorKey[] scaleKeys) {
        this.boneName = boneName;
        this.positionKeys = positionKeys == null ? new VectorKey[0] : positionKeys;
        this.rotationKeys = rotationKeys == null ? new RotationKey[0] : rotationKeys;
        this.scaleKeys = scaleKeys == null ? new VectorKey[0] : scaleKeys;
    }

    public String boneName() {
        return this.boneName;
    }

    public boolean hasPosition() {
        return this.positionKeys.length > 0;
    }

    public boolean hasRotation() {
        return this.rotationKeys.length > 0;
    }

    public boolean hasScale() {
        return this.scaleKeys.length > 0;
    }

    public int keyCount() {
        return this.positionKeys.length + this.rotationKeys.length + this.scaleKeys.length;
    }

    /** 轨道覆盖到的最长时间，用于反推动画长度。 */
    public float endTime() {
        float t = 0.0F;
        if (this.positionKeys.length > 0) {
            t = Math.max(t, this.positionKeys[this.positionKeys.length - 1].time());
        }
        if (this.rotationKeys.length > 0) {
            t = Math.max(t, this.rotationKeys[this.rotationKeys.length - 1].time());
        }
        if (this.scaleKeys.length > 0) {
            t = Math.max(t, this.scaleKeys[this.scaleKeys.length - 1].time());
        }
        return t;
    }

    /**
     * 求值并写入 {@code pose} 中该骨骼的局部 TRS。
     *
     * @param time          动画时间（秒），不做取模，由调用方处理循环
     * @param pose          目标姿态
     * @param blendWeight   与当前姿态的混合权重（0 完全保留旧姿态，1 完全采用本轨道）
     */
    public void evaluate(float time, SkeletonPose pose, float blendWeight) {
        int bone = pose.skeleton().boneIndex(this.boneName);
        if (bone < 0) {
            // 动画引用了骨架里不存在的骨骼：静默忽略，避免外部资源改一点就崩
            return;
        }
        if (this.positionKeys.length > 0) {
            Vector3f v = sampleVector(this.positionKeys, time, SCRATCH_POS.get());
            pose.blendTranslation(bone, v, blendWeight);
        }
        if (this.rotationKeys.length > 0) {
            Quaternionf q = sampleRotation(this.rotationKeys, time, SCRATCH_ROT.get());
            pose.blendRotation(bone, q, blendWeight);
        }
        if (this.scaleKeys.length > 0) {
            Vector3f v = sampleVector(this.scaleKeys, time, SCRATCH_SCALE.get());
            pose.blendScale(bone, v, blendWeight);
        }
    }

    /** 采样线程局部暂存，避免每帧新建对象。 */
    private static final ThreadLocal<Vector3f> SCRATCH_POS = ThreadLocal.withInitial(Vector3f::new);
    private static final ThreadLocal<Vector3f> SCRATCH_SCALE = ThreadLocal.withInitial(Vector3f::new);
    private static final ThreadLocal<Quaternionf> SCRATCH_ROT = ThreadLocal.withInitial(Quaternionf::new);

    private static Vector3f sampleVector(VectorKey[] keys, float time, Vector3f scratch) {
        if (keys.length == 1) {
            return scratch.set(keys[0].value());
        }
        int i = upperBound(keys, time);
        if (i <= 0) {
            return scratch.set(keys[0].value());
        }
        if (i >= keys.length) {
            return scratch.set(keys[keys.length - 1].value());
        }
        VectorKey a = keys[i - 1];
        VectorKey b = keys[i];
        if (a.interpolation() == Interpolation.STEP) {
            return scratch.set(a.value());
        }
        float span = b.time() - a.time();
        float t = span <= ObjMath.EPSILON ? 1.0F : (time - a.time()) / span;
        return ObjMath.lerp(a.value(), b.value(), Math.clamp(t, 0.0F, 1.0F), scratch);
    }

    private static Quaternionf sampleRotation(RotationKey[] keys, float time, Quaternionf scratch) {
        if (keys.length == 1) {
            return scratch.set(keys[0].value());
        }
        int i = upperBoundRotation(keys, time);
        if (i <= 0) {
            return scratch.set(keys[0].value());
        }
        if (i >= keys.length) {
            return scratch.set(keys[keys.length - 1].value());
        }
        RotationKey a = keys[i - 1];
        RotationKey b = keys[i];
        Interpolation interp = a.interpolation();
        if (interp == Interpolation.STEP) {
            return scratch.set(a.value());
        }
        float span = b.time() - a.time();
        float t = span <= ObjMath.EPSILON ? 1.0F : (time - a.time()) / span;
        t = Math.clamp(t, 0.0F, 1.0F);
        return interp == Interpolation.SLERP
                ? ObjMath.slerp(a.value(), b.value(), t, scratch)
                : ObjMath.nlerp(a.value(), b.value(), t, scratch);
    }

    /** 返回第一个 time 大于给定时间的下标。 */
    private static int upperBound(VectorKey[] keys, float time) {
        int lo = 0;
        int hi = keys.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (keys[mid].time() <= time) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private static int upperBoundRotation(RotationKey[] keys, float time) {
        int lo = 0;
        int hi = keys.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (keys[mid].time() <= time) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }
}
