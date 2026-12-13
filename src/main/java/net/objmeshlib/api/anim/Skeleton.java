package net.objmeshlib.api.anim;

import net.objmeshlib.api.math.ObjMath;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 骨骼层级（不可变）：名称、父子关系与绑定姿态（bind pose）。
 *
 * <p>约定：数组下标即骨骼 id，且父骨骼下标恒小于子骨骼下标（{@link Builder} 保证），
 * 因此 {@link SkeletonPose#update()} 只需一次从前往后的遍历即可求出全部全局矩阵。
 *
 * <p>本类只描述层级与绑定，不含任何动画数据；运行时可变状态在 {@link SkeletonPose}。
 */
public final class Skeleton {
    /** 只含一根 {@code root} 骨骼的骨架，用于没有动画的静态 OBJ。 */
    public static final Skeleton SINGLE_ROOT = builder().bone("root", null).build();

    private final String[] names;
    private final int[] parents;
    private final Vector3f[] bindTranslation;
    private final Quaternionf[] bindRotation;
    private final Vector3f[] bindScale;
    /** 旋转/缩放锚点（模型单位）。{@code null} 条目表示零锚点，与纯 TRS 等价。 */
    private final @Nullable Vector3f[] bindPivot;
    private final Matrix4f[] bindGlobal;
    private final Matrix4f[] inverseBindGlobal;
    private final Map<String, Integer> indexByName;
    private final int rootIndex;

    private Skeleton(Builder b) {
        int n = b.names.size();
        this.names = b.names.toArray(new String[0]);
        this.parents = b.parents.stream().mapToInt(Integer::intValue).toArray();
        this.bindTranslation = b.translations.toArray(new Vector3f[0]);
        this.bindRotation = b.rotations.toArray(new Quaternionf[0]);
        this.bindScale = b.scales.toArray(new Vector3f[0]);
        this.bindPivot = b.pivots.toArray(new Vector3f[0]);
        this.indexByName = new HashMap<>(Math.max(16, n * 2));
        for (int i = 0; i < n; i++) {
            this.indexByName.putIfAbsent(this.names[i], i);
        }

        // 逐骨骼累乘父级绑定矩阵，得到全局绑定矩阵与其逆
        this.bindGlobal = new Matrix4f[n];
        this.inverseBindGlobal = new Matrix4f[n];
        for (int i = 0; i < n; i++) {
            Matrix4f local = ObjMath.composePivotTRS(this.bindPivot[i], this.bindTranslation[i],
                    this.bindRotation[i], this.bindScale[i], new Matrix4f());
            int p = this.parents[i];
            Matrix4f global = p >= 0 ? new Matrix4f(this.bindGlobal[p]).mul(local) : local;
            this.bindGlobal[i] = global;
            this.inverseBindGlobal[i] = safeInvert(global);
        }

        int root = 0;
        for (int i = 0; i < n; i++) {
            if (this.parents[i] < 0) {
                root = i;
                break;
            }
        }
        this.rootIndex = root;
    }

    /**
     * 求逆并兜底。
     *
     * <p>JOML 1.10.5 的 {@code Matrix4f} 只有会抛异常的 {@code invert()}（没有
     * {@code invertAdjoint()}），而 Blockbench 允许把某一轴缩放动画到 0；
     * {@link Builder} 已经把退化缩放钳开，这里再兜一层，保证任何情况下都不炸骨架。
     */
    private static Matrix4f safeInvert(Matrix4f source) {
        Matrix4f out = new Matrix4f(source);
        try {
            return out.invert();
        } catch (RuntimeException singular) {
            // 奇异（极端退化层级）时退回单位阵：该骨骼的动画补偿失效，但模型不会整体崩掉
            return new Matrix4f();
        }
    }

    public int boneCount() {
        return this.names.length;
    }

    public String boneName(int index) {
        return this.names[index];
    }

    /** 骨骼名 → id；不存在返回 -1。 */
    public int boneIndex(String name) {
        Integer i = this.indexByName.get(name);
        return i == null ? -1 : i;
    }

    public boolean hasBone(String name) {
        return this.indexByName.containsKey(name);
    }

    /** 父骨骼 id，根骨骼返回 -1。 */
    public int parent(int index) {
        return this.parents[index];
    }

    public int rootIndex() {
        return this.rootIndex;
    }

    public List<String> boneNames() {
        return List.of(this.names);
    }

    /** 绑定姿态下的全局矩阵（拷贝）。 */
    public Matrix4f bindGlobalMatrix(int index) {
        return new Matrix4f(this.bindGlobal[index]);
    }

    /** 骨骼的局部绑定平移（只读，调用方不得修改）。 */
    public Vector3f bindTranslation(int index) {
        return this.bindTranslation[index];
    }

    /** 骨骼的局部绑定旋转（只读）。 */
    public Quaternionf bindRotation(int index) {
        return this.bindRotation[index];
    }

    /** 骨骼的局部绑定缩放（只读）。 */
    public Vector3f bindScale(int index) {
        return this.bindScale[index];
    }

    /** 骨骼的旋转/缩放锚点（只读）；{@code null} 表示零锚点。 */
    @Nullable
    public Vector3f bindPivot(int index) {
        return this.bindPivot[index];
    }

    /** 绑定姿态全局矩阵的逆，写入 dest。 */
    public Matrix4f inverseBindMatrix(int index, Matrix4f dest) {
        Matrix4f out = dest == null ? new Matrix4f() : dest;
        return out.set(this.inverseBindGlobal[index]);
    }

    /** 新建一个处于绑定姿态的可变姿态。 */
    public SkeletonPose newPose() {
        return new SkeletonPose(this);
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public String toString() {
        return "Skeleton{" + this.names.length + " bones, root=" + this.names[this.rootIndex] + '}';
    }

    /** 顺序构造骨架；父骨骼必须先于子骨骼添加。 */
    public static final class Builder {
        private final List<String> names = new ArrayList<>();
        private final List<Integer> parents = new ArrayList<>();
        private final List<Vector3f> translations = new ArrayList<>();
        private final List<Quaternionf> rotations = new ArrayList<>();
        private final List<Vector3f> scales = new ArrayList<>();
        private final List<@Nullable Vector3f> pivots = new ArrayList<>();
        /** {@link #bone(String, String, Vector3f, Vector3f, Vector3f)} 里欧拉角的解旋顺序。 */
        private String rotationOrder = ObjMath.ORDER_XYZ;

        /** 设定后续欧拉角形式 {@link #bone} 调用使用的轴顺序；不影响 {@link #boneQuat}。 */
        public Builder rotationOrder(String order) {
            this.rotationOrder = order == null ? ObjMath.ORDER_XYZ : order;
            return this;
        }

        /**
         * @param name        骨骼名，重复名字会被当作别名忽略
         * @param parentName  父骨骼名，{@code null} 表示挂到根
         * @param translation 局部平移（模型单位）
         * @param rotationEulerDegrees 局部欧拉旋转（角度制，顺序由 {@link #rotationOrder} 决定）
         * @param scale       局部缩放
         */
        public Builder bone(String name, @Nullable String parentName, Vector3f translation, Vector3f rotationEulerDegrees, Vector3f scale) {
            return bone(name, parentName, translation, rotationEulerDegrees, scale, null);
        }

        /**
         * 带锚点的版本。
         *
         * @param pivot 旋转 / 缩放锚点（模型单位），{@code null} 表示原点，与旧行为一致
         */
        public Builder bone(String name, @Nullable String parentName, Vector3f translation, Vector3f rotationEulerDegrees,
                Vector3f scale, @Nullable Vector3f pivot) {
            Quaternionf q = rotationEulerDegrees == null ? new Quaternionf()
                    : ObjMath.eulerDegreesToQuaternion(rotationEulerDegrees.x, rotationEulerDegrees.y,
                            rotationEulerDegrees.z, this.rotationOrder);
            return boneQuat(name, parentName, translation, q, scale, pivot);
        }

        /** 直接给定四元数的形式，供 Blockbench 等需要自定义轴序 / 镜像共轭的装载器使用。 */
        public Builder boneQuat(String name, @Nullable String parentName, Vector3f translation, Quaternionf rotation,
                Vector3f scale, @Nullable Vector3f pivot) {
            int parentIndex = parentName == null ? -1 : boneIndex(parentName);
            if (parentName != null && parentIndex < 0) {
                throw new IllegalArgumentException("骨骼 " + name + " 的父骨骼 " + parentName + " 尚未添加（必须先父后子）");
            }
            this.names.add(name);
            this.parents.add(parentIndex);
            this.translations.add(translation == null ? new Vector3f() : new Vector3f(translation));
            this.rotations.add(rotation == null ? new Quaternionf() : new Quaternionf(rotation));
            this.scales.add(scale == null ? new Vector3f(1.0F, 1.0F, 1.0F) : nonDegenerate(scale));
            this.pivots.add(pivot == null || (pivot.x == 0.0F && pivot.y == 0.0F && pivot.z == 0.0F)
                    ? null : new Vector3f(pivot));
            return this;
        }

        /**
         * 把 0 缩放钳成 {@code ±1.0E-6F}：否则该骨骼的全局矩阵不可逆，
         * 绑定矩阵求逆会直接让整副骨架装载失败。视觉上与 0 缩放无法区分。
         */
        private static Vector3f nonDegenerate(Vector3f source) {
            return new Vector3f(axis(source.x), axis(source.y), axis(source.z));
        }

        private static float axis(float value) {
            if (value > 1.0E-6F || value < -1.0E-6F) {
                return value;
            }
            return value < 0.0F ? -1.0E-6F : 1.0E-6F;
        }

        public Builder bone(String name, @Nullable String parentName) {
            return bone(name, parentName, new Vector3f(), new Vector3f(), new Vector3f(1.0F, 1.0F, 1.0F));
        }

        private int boneIndex(String name) {
            return this.names.indexOf(name);
        }

        public Skeleton build() {
            if (this.names.isEmpty()) {
                throw new IllegalStateException("骨架至少需要一根骨骼");
            }
            return new Skeleton(this);
        }
    }
}
