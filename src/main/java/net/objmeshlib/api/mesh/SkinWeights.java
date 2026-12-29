package net.objmeshlib.api.mesh;

import net.objmeshlib.api.anim.Skeleton;
import org.jetbrains.annotations.Nullable;

/**
 * 平滑蒙皮权重：每个顶点最多 {@link #MAX_INFLUENCES} 根骨骼的索引与权重。
 *
 * <p>默认路径仍是「材质分组 → 单骨刚性」。使用方通过
 * {@link ObjGeometry#withSkinWeights(SkinWeights)} 挂上本对象后，CPU 渲染路径按权重混合
 * {@link net.objmeshlib.api.anim.SkeletonPose#modelMatrix(int, org.joml.Matrix4f)}；
 * 有权重时自动禁用常驻 VBO（装箱顶点不含蒙皮属性，避免破坏既有上传契约）。
 *
 * <p>权重文件格式见 {@link SkinWeightLoader}。
 */
public final class SkinWeights {
    public static final int MAX_INFLUENCES = 4;

    private final int vertexCount;
    /** {@code vertexCount * MAX_INFLUENCES}，未使用槽为 {@code -1}。 */
    private final int[] boneIndices;
    /** 与 {@link #boneIndices} 对齐；未使用槽为 0。 */
    private final float[] weights;

    public SkinWeights(int vertexCount, int[] boneIndices, float[] weights) {
        if (vertexCount < 0) {
            throw new IllegalArgumentException("vertexCount < 0");
        }
        int need = vertexCount * MAX_INFLUENCES;
        if (boneIndices.length != need || weights.length != need) {
            throw new IllegalArgumentException(
                    "boneIndices/weights 长度必须是 vertexCount*" + MAX_INFLUENCES
                            + "，got bones=" + boneIndices.length + " weights=" + weights.length
                            + " vertexCount=" + vertexCount);
        }
        this.vertexCount = vertexCount;
        this.boneIndices = boneIndices.clone();
        this.weights = weights.clone();
        normalizeInPlace();
    }

    public int vertexCount() {
        return this.vertexCount;
    }

    public int boneIndex(int vertex, int influence) {
        return this.boneIndices[vertex * MAX_INFLUENCES + influence];
    }

    public float weight(int vertex, int influence) {
        return this.weights[vertex * MAX_INFLUENCES + influence];
    }

    /** 只读：请勿修改。 */
    public int[] boneIndicesRaw() {
        return this.boneIndices;
    }

    /** 只读：请勿修改。 */
    public float[] weightsRaw() {
        return this.weights;
    }

    /**
     * 从材质分组的单骨绑定生成刚性权重（每顶点权重 1.0 落到该分组骨骼；无骨骼名 → 根）。
     * 便于把既有模型升级成「可叠加权重文件」而不改顶点布局。
     */
    public static SkinWeights fromRigidGroups(ObjGeometry geometry, Skeleton skeleton) {
        int n = geometry.vertexCount();
        int[] bones = new int[n * MAX_INFLUENCES];
        float[] w = new float[n * MAX_INFLUENCES];
        java.util.Arrays.fill(bones, -1);
        int root = skeleton.rootIndex();
        // 默认全部挂根，再被分组覆盖
        for (int v = 0; v < n; v++) {
            bones[v * MAX_INFLUENCES] = root;
            w[v * MAX_INFLUENCES] = 1.0F;
        }
        for (ObjMaterialGroup group : geometry.groups()) {
            String name = group.boneName();
            int bi = name == null ? root : skeleton.boneIndex(name);
            if (bi < 0) {
                bi = root;
            }
            int[] idx = group.triangleIndices();
            for (int i = 0; i < idx.length; i++) {
                int v = idx[i];
                int base = v * MAX_INFLUENCES;
                bones[base] = bi;
                w[base] = 1.0F;
                for (int k = 1; k < MAX_INFLUENCES; k++) {
                    bones[base + k] = -1;
                    w[base + k] = 0.0F;
                }
            }
        }
        return new SkinWeights(n, bones, w);
    }

    private void normalizeInPlace() {
        for (int v = 0; v < this.vertexCount; v++) {
            int base = v * MAX_INFLUENCES;
            float sum = 0.0F;
            for (int k = 0; k < MAX_INFLUENCES; k++) {
                if (this.boneIndices[base + k] < 0) {
                    this.weights[base + k] = 0.0F;
                    continue;
                }
                if (this.weights[base + k] < 0.0F) {
                    this.weights[base + k] = 0.0F;
                }
                sum += this.weights[base + k];
            }
            if (sum > 1.0e-6F) {
                float inv = 1.0F / sum;
                for (int k = 0; k < MAX_INFLUENCES; k++) {
                    this.weights[base + k] *= inv;
                }
            } else {
                // 全零：落到第一槽（调用方应保证骨骼索引有效；此处仅避免 NaN）
                this.boneIndices[base] = Math.max(this.boneIndices[base], 0);
                this.weights[base] = 1.0F;
                for (int k = 1; k < MAX_INFLUENCES; k++) {
                    this.boneIndices[base + k] = -1;
                    this.weights[base + k] = 0.0F;
                }
            }
        }
    }

    /**
     * 可变建造器：按顶点写入影响；{@link #build()} 时归一化。
     */
    public static final class Builder {
        private final int vertexCount;
        private final int[] boneIndices;
        private final float[] weights;

        public Builder(int vertexCount) {
            this.vertexCount = vertexCount;
            this.boneIndices = new int[vertexCount * MAX_INFLUENCES];
            this.weights = new float[vertexCount * MAX_INFLUENCES];
            java.util.Arrays.fill(this.boneIndices, -1);
        }

        public Builder set(int vertex, int slot, int boneIndex, float weight) {
            if (vertex < 0 || vertex >= this.vertexCount) {
                throw new IndexOutOfBoundsException("vertex=" + vertex);
            }
            if (slot < 0 || slot >= MAX_INFLUENCES) {
                throw new IndexOutOfBoundsException("slot=" + slot);
            }
            int i = vertex * MAX_INFLUENCES + slot;
            this.boneIndices[i] = boneIndex;
            this.weights[i] = weight;
            return this;
        }

        public SkinWeights build() {
            return new SkinWeights(this.vertexCount, this.boneIndices, this.weights);
        }
    }
}
