package net.objmeshlib.api.anim;

import net.objmeshlib.api.math.ObjMath;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 单根骨骼的动画轨道：平移 / 旋转 / 缩放 / 显隐四组关键帧，任一组可为空。
 *
 * <p>插值语义（对应 {@link Interpolation}）：
 * <ul>
 *     <li>{@code LINEAR}：平移、缩放按分量线性插值；旋转按 nlerp（带短弧修正的归一化线性插值）。</li>
 *     <li>{@code STEP}：直接取区间起始关键帧的值。</li>
 *     <li>{@code SLERP}：仅旋转轨道有效，球面匀速插值。</li>
 *     <li>{@code CATMULL_ROM}：均匀参数 Catmull-Rom，以区间两端关键帧的前邻 / 后邻关键帧
 *         作为控点；端点段重复使用首 / 末关键帧，因此曲线仍然精确过每一个关键帧。</li>
 *     <li>{@code BEZIER}：本类不直接实现，由 {@code BbAnimationLoader} 在装载期把每段
 *         贝塞尔曲线烘焙成密集的 {@code LINEAR} 子关键帧（与 Blockbench 自己采样 200 点
 *         再解 y 的做法同构），语义无损且运行时不必额外携带句柄数据。</li>
 * </ul>
 * 关键帧必须按 {@code time} 升序，由各装载器在解析时排序保证。
 *
 * <p>旋转关键帧如果带了 {@code eulerDegrees}（Blockbench 路线），则按分量插值欧拉角
 * 再转四元数，而不是在四元数域 nlerp——这是 Blockbench 的真实行为（它始终在
 * {@code THREE.Euler} 上叠加），对于单轴多回、超过 180° 的旋转两者差异很大。
 */
public final class BoneTrack {
    /** 关键帧插值方式。 */
    public enum Interpolation {
        LINEAR,
        STEP,
        SLERP,
        CATMULL_ROM,
        /** 仅用于源格式识别；装载期已烘焙为 {@link #LINEAR} 子关键帧。 */
        BEZIER;

        /** 宽松解析：大小写、下划线、连字符均可；无法识别时回退 {@link #LINEAR}。 */
        public static Interpolation parse(@Nullable String raw) {
            if (raw == null) {
                return LINEAR;
            }
            String s = raw.trim().toLowerCase(java.util.Locale.ROOT).replace("-", "_").replace(" ", "");
            return switch (s) {
                case "step", "constant", "nearest" -> STEP;
                case "slerp" -> SLERP;
                case "catmullrom", "catmull_rom", "smooth", "spline" -> CATMULL_ROM;
                case "bezier" -> BEZIER;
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

    /**
     * 旋转关键帧。{@code value} 恒可用；{@code eulerDegrees} 非空时求值优先走欧拉分量插值，
     * 顺序由所属轨道的 {@link BoneTrack#rotationOrder()} 决定。
     */
    public record RotationKey(float time, Quaternionf value, Interpolation interpolation, @Nullable Vector3f eulerDegrees) {
        public RotationKey(float time, Quaternionf value, Interpolation interpolation) {
            this(time, value, interpolation, null);
        }

        public RotationKey(float time, Quaternionf value) {
            this(time, value, Interpolation.LINEAR, null);
        }
    }

    /**
     * 部件显隐关键帧。{@code visible=false} 时渲染器跳过绑到该骨骼（及其子孙）的分组。
     * Blockbench 的 {@code visibility} 通道通常是 0/1 阶跃，默认 {@link Interpolation#STEP}。
     */
    public record VisibilityKey(float time, boolean visible, Interpolation interpolation) {
        public VisibilityKey(float time, boolean visible) {
            this(time, visible, Interpolation.STEP);
        }
    }

    private final String boneName;
    private final VectorKey[] positionKeys;
    private final RotationKey[] rotationKeys;
    private final VectorKey[] scaleKeys;
    private final VisibilityKey[] visibilityKeys;
    private final String rotationOrder;

    public BoneTrack(String boneName, VectorKey[] positionKeys, RotationKey[] rotationKeys, VectorKey[] scaleKeys) {
        this(boneName, positionKeys, rotationKeys, scaleKeys, null, ObjMath.ORDER_XYZ);
    }

    public BoneTrack(String boneName, VectorKey[] positionKeys, RotationKey[] rotationKeys, VectorKey[] scaleKeys,
            String rotationOrder) {
        this(boneName, positionKeys, rotationKeys, scaleKeys, null, rotationOrder);
    }

    public BoneTrack(
            String boneName,
            VectorKey[] positionKeys,
            RotationKey[] rotationKeys,
            VectorKey[] scaleKeys,
            @Nullable VisibilityKey[] visibilityKeys,
            String rotationOrder
    ) {
        this.boneName = boneName;
        this.positionKeys = positionKeys == null ? new VectorKey[0] : positionKeys;
        this.rotationKeys = rotationKeys == null ? new RotationKey[0] : rotationKeys;
        this.scaleKeys = scaleKeys == null ? new VectorKey[0] : scaleKeys;
        this.visibilityKeys = visibilityKeys == null ? new VisibilityKey[0] : visibilityKeys;
        this.rotationOrder = rotationOrder == null ? ObjMath.ORDER_XYZ : rotationOrder;
    }

    /** 欧拉型旋转关键帧转四元数时使用的轴顺序。 */
    public String rotationOrder() {
        return this.rotationOrder;
    }

    public String boneName() {
        return this.boneName;
    }

    /** 位置关键帧（只读数组，调用方不得改写其中的向量）。 */
    public VectorKey[] positionKeys() {
        return this.positionKeys;
    }

    /** 旋转关键帧（只读数组）。 */
    public RotationKey[] rotationKeys() {
        return this.rotationKeys;
    }

    /** 缩放关键帧（只读数组）。 */
    public VectorKey[] scaleKeys() {
        return this.scaleKeys;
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

    public boolean hasVisibility() {
        return this.visibilityKeys.length > 0;
    }

    public VisibilityKey[] visibilityKeys() {
        return this.visibilityKeys;
    }

    public int keyCount() {
        return this.positionKeys.length + this.rotationKeys.length
                + this.scaleKeys.length + this.visibilityKeys.length;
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
        if (this.visibilityKeys.length > 0) {
            t = Math.max(t, this.visibilityKeys[this.visibilityKeys.length - 1].time());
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
            Quaternionf q = sampleRotation(this.rotationKeys, time, this.rotationOrder, SCRATCH_ROT.get());
            pose.blendRotation(bone, q, blendWeight);
        }
        if (this.scaleKeys.length > 0) {
            Vector3f v = sampleVector(this.scaleKeys, time, SCRATCH_SCALE.get());
            pose.blendScale(bone, v, blendWeight);
        }
        if (this.visibilityKeys.length > 0 && blendWeight > 0.5F) {
            pose.setVisible(bone, sampleVisibility(this.visibilityKeys, time));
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
        Interpolation interp = a.interpolation();
        if (interp == Interpolation.STEP) {
            return scratch.set(a.value());
        }
        float span = b.time() - a.time();
        float t = span <= ObjMath.EPSILON ? 1.0F : (time - a.time()) / span;
        t = Math.clamp(t, 0.0F, 1.0F);
        if (interp == Interpolation.CATMULL_ROM) {
            return catmullRom(valueOf(keys, i - 2), a.value(), b.value(), valueOf(keys, i + 1), t, scratch);
        }
        return ObjMath.lerp(a.value(), b.value(), t, scratch);
    }

    /** 越界时重复端点关键帧（等价于钳切邻点），保证首末段仍过到声明值。 */
    private static Vector3f valueOf(VectorKey[] keys, int index) {
        if (index < 0) {
            return keys[0].value();
        }
        return index >= keys.length ? keys[keys.length - 1].value() : keys[index].value();
    }

    /**
     * 均匀参数 Catmull-Rom（与 Blockbench 用的 {@code THREE.SplineCurve} 同族）：
     * 等价于切线 {@code 0.5*(P2-P0)} / {@code 0.5*(P3-P1)} 的三次 Hermite 曲线。
     */
    private static Vector3f catmullRom(Vector3f p0, Vector3f p1, Vector3f p2, Vector3f p3, float t, Vector3f dest) {
        float t2 = t * t;
        float t3 = t2 * t;
        dest.x = 0.5F * ((2.0F * p1.x) + (-p0.x + p2.x) * t
                + (2.0F * p0.x - 5.0F * p1.x + 4.0F * p2.x - p3.x) * t2
                + (-p0.x + 3.0F * p1.x - 3.0F * p2.x + p3.x) * t3);
        dest.y = 0.5F * ((2.0F * p1.y) + (-p0.y + p2.y) * t
                + (2.0F * p0.y - 5.0F * p1.y + 4.0F * p2.y - p3.y) * t2
                + (-p0.y + 3.0F * p1.y - 3.0F * p2.y + p3.y) * t3);
        dest.z = 0.5F * ((2.0F * p1.z) + (-p0.z + p2.z) * t
                + (2.0F * p0.z - 5.0F * p1.z + 4.0F * p2.z - p3.z) * t2
                + (-p0.z + 3.0F * p1.z - 3.0F * p2.z + p3.z) * t3);
        return dest;
    }

    private static Quaternionf sampleRotation(RotationKey[] keys, float time, String order, Quaternionf scratch) {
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
        Vector3f ea = a.eulerDegrees();
        Vector3f eb = b.eulerDegrees();
        if (ea != null && eb != null && interp != Interpolation.SLERP) {
            // Blockbench 语义：在欧拉分量上插值，再按轴顺序组装四元数
            Vector3f e = EulerScratch.get();
            if (interp == Interpolation.CATMULL_ROM) {
                catmullRom(eulerOf(keys, i - 2), ea, eb, eulerOf(keys, i + 1), t, e);
            } else {
                ObjMath.lerp(ea, eb, t, e);
            }
            return scratch.set(ObjMath.eulerDegreesToQuaternion(e.x, e.y, e.z, order));
        }
        return interp == Interpolation.SLERP
                ? ObjMath.slerp(a.value(), b.value(), t, scratch)
                : ObjMath.nlerp(a.value(), b.value(), t, scratch);
    }

    private static Vector3f eulerOf(RotationKey[] keys, int index) {
        RotationKey k = keys[Math.clamp(index, 0, keys.length - 1)];
        Vector3f e = k.eulerDegrees();
        return e != null ? e : ObjMath.quaternionToEulerDegrees(k.value());
    }

    private static final ThreadLocal<Vector3f> EulerScratch = ThreadLocal.withInitial(Vector3f::new);

    private static boolean sampleVisibility(VisibilityKey[] keys, float time) {
        if (keys.length == 1) {
            return keys[0].visible();
        }
        int i = upperBoundVisibility(keys, time);
        if (i <= 0) {
            return keys[0].visible();
        }
        if (i >= keys.length) {
            return keys[keys.length - 1].visible();
        }
        VisibilityKey a = keys[i - 1];
        VisibilityKey b = keys[i];
        if (a.interpolation() == Interpolation.STEP || a.interpolation() == Interpolation.BEZIER) {
            return a.visible();
        }
        float span = b.time() - a.time();
        float t = span <= ObjMath.EPSILON ? 1.0F : (time - a.time()) / span;
        float av = a.visible() ? 1.0F : 0.0F;
        float bv = b.visible() ? 1.0F : 0.0F;
        return (av + (bv - av) * Math.clamp(t, 0.0F, 1.0F)) >= 0.5F;
    }

    private static int upperBoundVisibility(VisibilityKey[] keys, float time) {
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
