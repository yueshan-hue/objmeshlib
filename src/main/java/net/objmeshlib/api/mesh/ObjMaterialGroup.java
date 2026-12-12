package net.objmeshlib.api.mesh;

import org.jetbrains.annotations.Nullable;

/**
 * 材质分组：一次 {@code usemtl} 之内、且属于同一根骨骼的所有三角形。
 *
 * <p>这是渲染侧的最小提交单元 —— 同一个分组保证「同材质 + 同骨骼」，
 * 因此可以一次 {@code getBuffer(RenderType)} + 一次矩阵切换画完，减少批次打断。
 *
 * <p>索引指向 {@link ObjGeometry#vertices()} 的顶点序号（不是 float 下标）。
 */
public final class ObjMaterialGroup {
    private final String name;
    private final ObjMaterial material;
    private final int[] triangleIndices;
    @Nullable
    private final String boneName;

    /**
     * @param name            OBJ 中 {@code g}/{@code o} 的名称（可能为空串）
     * @param material        该分组使用的材质
     * @param triangleIndices 三角形索引，长度必须是 3 的倍数
     * @param boneName        绑定的骨骼名，{@code null} 表示跟随根骨骼
     */
    public ObjMaterialGroup(String name, ObjMaterial material, int[] triangleIndices, @Nullable String boneName) {
        if (triangleIndices.length % 3 != 0) {
            throw new IllegalArgumentException("triangleIndices 必须是三角形(3 个索引)的整数倍: " + triangleIndices.length);
        }
        this.name = name;
        this.material = material;
        this.triangleIndices = triangleIndices;
        this.boneName = boneName;
    }

    public String name() {
        return this.name;
    }

    public ObjMaterial material() {
        return this.material;
    }

    /** 只读视图：请勿修改返回的数组。 */
    public int[] triangleIndices() {
        return this.triangleIndices;
    }

    public int triangleCount() {
        return this.triangleIndices.length / 3;
    }

    @Nullable
    public String boneName() {
        return this.boneName;
    }

    /** 该分组在顶点数组中的第 i 个三角形的三个顶点索引便捷读取。 */
    public int index(int triangle, int corner) {
        return this.triangleIndices[triangle * 3 + corner];
    }

    @Override
    public String toString() {
        return "Group{" + this.name + "/" + this.material.name() + ", tris=" + triangleCount() + ", bone=" + this.boneName + '}';
    }
}
