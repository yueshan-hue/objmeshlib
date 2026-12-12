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
        this.indexByName = new HashMap<>(Math.max(16, n * 2));
        for (int i = 0; i < n; i++) {
            this.indexByName.putIfAbsent(this.names[i], i);
        }

        // 逐骨骼累乘父级绑定矩阵，得到全局绑定矩阵与其逆
        this.bindGlobal = new Matrix4f[n];
        this.inverseBindGlobal = new Matrix4f[n];
        for (int i = 0; i < n; i++) {
            Matrix4f local = ObjMath.composeTRS(this.bindTranslation[i], this.bindRotation[i], this.bindScale[i], new Matrix4f());
            int p = this.parents[i];
            Matrix4f global = p >= 0 ? new Matrix4f(this.bindGlobal[p]).mul(local) : local;
            this.bindGlobal[i] = global;
            this.inverseBindGlobal[i] = new Matrix4f(global).invert();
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

        /**
         * @param name        骨骼名，重复名字会被当作别名忽略
         * @param parentName  父骨骼名，{@code null} 表示挂到根
         * @param translation 局部平移（模型单位）
         * @param rotationEulerDegrees 局部欧拉旋转（角度制，XYZ）
         * @param scale       局部缩放
         */
        public Builder bone(String name, @Nullable String parentName, Vector3f translation, Vector3f rotationEulerDegrees, Vector3f scale) {
            int parentIndex = parentName == null ? -1 : boneIndex(parentName);
            if (parentName != null && parentIndex < 0) {
                throw new IllegalArgumentException("骨骼 " + name + " 的父骨骼 " + parentName + " 尚未添加（必须先父后子）");
            }
            this.names.add(name);
            this.parents.add(parentIndex);
            this.translations.add(translation == null ? new Vector3f() : new Vector3f(translation));
            this.rotations.add(rotationEulerDegrees == null
                    ? new Quaternionf()
                    : ObjMath.eulerDegreesToQuaternion(rotationEulerDegrees.x, rotationEulerDegrees.y, rotationEulerDegrees.z));
            this.scales.add(scale == null ? new Vector3f(1.0F, 1.0F, 1.0F) : new Vector3f(scale));
            return this;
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
