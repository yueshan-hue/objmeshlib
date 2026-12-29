package net.objmeshlib.api.anim;

import net.objmeshlib.api.math.ObjMath;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 骨架在某一时刻的可变姿态。
 *
 * <p>使用方式（渲染帧内）：
 * <ol>
 *     <li>{@link AnimationPlayer#update(float)} 写入各骨骼局部 TRS；</li>
 *     <li>{@link #update()} 一次性求出全局矩阵；</li>
 *     <li>渲染器对每个材质分组取 {@link #modelMatrix(int, Matrix4f)} 作为该分组的模型矩阵。</li>
 * </ol>
 *
 * <p>非线程安全：每个渲染实体（或每个使用方）应持有自己的实例。
 */
public final class SkeletonPose {
    private final Skeleton skeleton;
    private final Vector3f[] translation;
    private final Quaternionf[] rotation;
    private final Vector3f[] scale;
    private final Matrix4f[] global;
    private final Matrix4f[] localMatrix;
    /** 逐骨骼显隐；{@code false} 时渲染器跳过该骨及其子孙上的网格分组。 */
    private final boolean[] visible;
    /** 复用暂存：避免每次 modelMatrix 都 new 一个 Matrix4f。 */
    private final Matrix4f inverseBindScratch = new Matrix4f();
    private boolean dirty = true;

    SkeletonPose(Skeleton skeleton) {
        this.skeleton = skeleton;
        int n = skeleton.boneCount();
        this.translation = new Vector3f[n];
        this.rotation = new Quaternionf[n];
        this.scale = new Vector3f[n];
        this.global = new Matrix4f[n];
        this.localMatrix = new Matrix4f[n];
        this.visible = new boolean[n];
        for (int i = 0; i < n; i++) {
            this.translation[i] = new Vector3f();
            this.rotation[i] = new Quaternionf();
            this.scale[i] = new Vector3f(1.0F, 1.0F, 1.0F);
            this.global[i] = new Matrix4f();
            this.localMatrix[i] = new Matrix4f();
            this.visible[i] = true;
        }
        resetToBind();
    }

    public Skeleton skeleton() {
        return this.skeleton;
    }

    /** 直接改写了 translation/rotation/scale 向量后调用，强制下次 {@link #update()} 重建矩阵。 */
    public void markDirty() {
        this.dirty = true;
    }

    /** 恢复为绑定姿态（局部 TRS 回到骨架里定义的静止值；显隐全部重置为可见）。 */
    public void resetToBind() {
        for (int i = 0; i < this.skeleton.boneCount(); i++) {
            Vector3f bt = this.skeleton.bindTranslation(i);
            Quaternionf br = this.skeleton.bindRotation(i);
            Vector3f bs = this.skeleton.bindScale(i);
            this.translation[i].set(bt);
            this.rotation[i].set(br);
            this.scale[i].set(bs);
            this.visible[i] = true;
        }
        this.dirty = true;
    }

    /** 设置该骨骼本帧是否可见（不影响子骨自己的标志；渲染时看层级）。 */
    public void setVisible(int bone, boolean visible) {
        if (bone >= 0 && bone < this.visible.length) {
            this.visible[bone] = visible;
        }
    }

    /** 该骨骼自身的显隐标志（不含父链）。 */
    public boolean isVisible(int bone) {
        return bone < 0 || bone >= this.visible.length || this.visible[bone];
    }

    /**
     * 该骨骼及其祖先是否都可见。分组绑到某骨时应用这个判定，
     * 这样隐藏父骨会一并藏掉子骨上的网格。
     */
    public boolean isHierarchyVisible(int bone) {
        int i = bone;
        int guard = 0;
        while (i >= 0 && guard++ < 256) {
            if (i >= this.visible.length || !this.visible[i]) {
                return false;
            }
            i = this.skeleton.parent(i);
        }
        return true;
    }

    /** 名称版；骨骼不存在时视为可见。 */
    public boolean isHierarchyVisible(String boneName) {
        int i = this.skeleton.boneIndex(boneName);
        return i < 0 || isHierarchyVisible(i);
    }

    public void setTranslation(int bone, Vector3f v) {
        this.translation[bone].set(v);
        this.dirty = true;
    }

    public void setRotation(int bone, Quaternionf q) {
        this.rotation[bone].set(q);
        this.dirty = true;
    }

    public void setScale(int bone, Vector3f v) {
        this.scale[bone].set(v);
        this.dirty = true;
    }

    /** 以 {@code weight} 权重向目标平移混合（用于淡入淡出 / 多层动画叠加）。 */
    public void blendTranslation(int bone, Vector3f target, float weight) {
        if (weight >= 1.0F) {
            this.translation[bone].set(target);
        } else if (weight > 0.0F) {
            ObjMath.lerp(this.translation[bone], target, weight, this.translation[bone]);
        }
        this.dirty = true;
    }

    public void blendRotation(int bone, Quaternionf target, float weight) {
        if (weight >= 1.0F) {
            this.rotation[bone].set(target);
        } else if (weight > 0.0F) {
            ObjMath.nlerp(this.rotation[bone], target, weight, this.rotation[bone]);
        }
        this.dirty = true;
    }

    public void blendScale(int bone, Vector3f target, float weight) {
        if (weight >= 1.0F) {
            this.scale[bone].set(target);
        } else if (weight > 0.0F) {
            ObjMath.lerp(this.scale[bone], target, weight, this.scale[bone]);
        }
        this.dirty = true;
    }

    public Vector3f translation(int bone) {
        return this.translation[bone];
    }

    public Quaternionf rotation(int bone) {
        return this.rotation[bone];
    }

    public Vector3f scale(int bone) {
        return this.scale[bone];
    }

    /**
     * 重算全局矩阵。骨骼按「父在前」排列，因此单趟遍历即可。
     * 若自上次 {@code update} 后没有任何写入，调用是空操作。
     */
    public void update() {
        if (!this.dirty) {
            return;
        }
        int n = this.skeleton.boneCount();
        for (int i = 0; i < n; i++) {
            ObjMath.composePivotTRS(this.skeleton.bindPivot(i), this.translation[i], this.rotation[i],
                    this.scale[i], this.localMatrix[i]);
            int p = this.skeleton.parent(i);
            if (p < 0) {
                this.global[i].set(this.localMatrix[i]);
            } else {
                this.global[i].set(this.global[p]).mul(this.localMatrix[i]);
            }
        }
        this.dirty = false;
    }

    /** 全局姿态矩阵（相对骨架根），写入 dest。 */
    public Matrix4f globalMatrix(int bone, Matrix4f dest) {
        update();
        Matrix4f out = dest == null ? new Matrix4f() : dest;
        return out.set(this.global[bone]);
    }

    /**
     * 该骨骼的「模型矩阵」= 当前全局姿态 × 绑定全局矩阵的逆。
     *
     * <p>这是渲染器真正要用的矩阵：绑定姿态下它恰好是单位阵，
     * 因此顶点保持在建模时的位置，动画越明显偏离越大，符合蒙皮惯例。
     */
    public Matrix4f modelMatrix(int bone, Matrix4f dest) {
        update();
        Matrix4f out = dest == null ? new Matrix4f() : dest;
        out.set(this.global[bone]);
        this.skeleton.inverseBindMatrix(bone, this.inverseBindScratch);
        return out.mul(this.inverseBindScratch);
    }

    /** 名称版便捷方法；骨骼不存在时写入单位阵并返回 false 之外仍安全可用。 */
    public Matrix4f modelMatrix(String bone, Matrix4f dest) {
        int i = this.skeleton.boneIndex(bone);
        if (i < 0) {
            Matrix4f out = dest == null ? new Matrix4f() : dest;
            return out.identity();
        }
        return modelMatrix(i, dest);
    }

    /** 根骨骼的模型矩阵（没有骨架时等价于「整体变换」）。 */
    public Matrix4f rootMatrix(Matrix4f dest) {
        return modelMatrix(this.skeleton.rootIndex(), dest);
    }

    /** 姿态是否与骨架结构不一致（外部骨架被换掉时应重建）。 */
    public boolean matches(Skeleton other) {
        return this.skeleton == other;
    }
}
