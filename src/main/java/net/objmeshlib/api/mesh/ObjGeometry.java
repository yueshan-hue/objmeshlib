package net.objmeshlib.api.mesh;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector2f;
import org.joml.Vector3f;

import java.util.List;
import java.util.Set;

/**
 * 解析完成、可直接用于渲染的不可变网格。
 *
 * <h2>顶点布局</h2>
 * 交错 {@code float} 数组，步长 {@link #STRIDE_FLOATS}：
 * <pre>x, y, z, nx, ny, nz, u, v</pre>
 * 位置 / 法线已经按 {@link net.objmeshlib.api.ObjParseOptions} 转换到 Minecraft 空间，
 * UV 已按需翻转 V，三角形已经扇形三角化并去重，外部无需再做任何预处理。
 *
 * <h2>线程</h2>
 * 本对象完全不可变，可在资源重载的异步阶段构建、在渲染线程读取。
 * VBO 上传不在这里发生，见 {@code net.objmeshlib.internal.gpu.MeshBufferManager}。
 */
public final class ObjGeometry {
    /** 每个顶点的 float 数量：position(3) + normal(3) + uv(2)。 */
    public static final int STRIDE_FLOATS = 8;
    /** 每个顶点的字节数，供 VBO / ByteBuffer 布局使用。 */
    public static final int STRIDE_BYTES = STRIDE_FLOATS * Float.BYTES;

    private final ResourceLocation source;
    private final float[] vertices;
    private final List<ObjMaterialGroup> groups;
    private final ObjBounds bounds;
    private final Stats stats;
    /** true 表示这是「资源缺失 / 解析失败」的占位模型（missing model），不是真实空网格。 */
    private final boolean missing;
    /** 源文件自带的动画（bbmodel 的 {@code animations[]}）；{@code null} 表示无。 */
    @Nullable
    private final net.objmeshlib.api.anim.AnimationResource embeddedAnimation;
    /** 可选平滑蒙皮权重；{@code null} 表示沿用材质分组单骨刚性。 */
    @Nullable
    private final SkinWeights skinWeights;

    public ObjGeometry(ResourceLocation source, float[] vertices, List<ObjMaterialGroup> groups, ObjBounds bounds, Stats stats) {
        this(source, vertices, groups, bounds, stats, null, false, null);
    }

    private ObjGeometry(ResourceLocation source, float[] vertices, List<ObjMaterialGroup> groups, ObjBounds bounds, Stats stats,
            @Nullable net.objmeshlib.api.anim.AnimationResource embeddedAnimation, boolean missing,
            @Nullable SkinWeights skinWeights) {
        if (vertices.length % STRIDE_FLOATS != 0) {
            throw new IllegalArgumentException("顶点数组长度必须是 " + STRIDE_FLOATS + " 的倍数");
        }
        this.source = source;
        this.vertices = vertices;
        this.groups = List.copyOf(groups);
        this.bounds = bounds;
        this.stats = stats;
        this.embeddedAnimation = embeddedAnimation;
        this.missing = missing;
        if (skinWeights != null && skinWeights.vertexCount() != vertices.length / STRIDE_FLOATS) {
            throw new IllegalArgumentException("SkinWeights.vertexCount=" + skinWeights.vertexCount()
                    + " != geometry=" + (vertices.length / STRIDE_FLOATS));
        }
        this.skinWeights = skinWeights;
    }

    public ObjGeometry(ResourceLocation source, float[] vertices, List<ObjMaterialGroup> groups, ObjBounds bounds, Stats stats,
            @Nullable net.objmeshlib.api.anim.AnimationResource embeddedAnimation) {
        this(source, vertices, groups, bounds, stats, embeddedAnimation, false, null);
    }

    /**
     * 挂上平滑蒙皮权重的副本（不加权重时行为与旧版完全一致）。
     * 权重顶点数量必须等于 {@link #vertexCount()}。
     */
    public ObjGeometry withSkinWeights(@Nullable SkinWeights weights) {
        if (weights == this.skinWeights) {
            return this;
        }
        return new ObjGeometry(this.source, this.vertices, this.groups, this.bounds, this.stats,
                this.embeddedAnimation, this.missing, weights);
    }

    @Nullable
    public SkinWeights skinWeights() {
        return this.skinWeights;
    }

    /** 是否带有与顶点数量对齐的平滑蒙皮权重。 */
    public boolean hasSkinWeights() {
        return this.skinWeights != null;
    }

    /**
     * 源工程内嵌的动画资源（包含与顶点对应的骨架）。仅 BB 系格式会填充，
     * OBJ / MTL 路径永远是 {@code null}。使用方没有显式指定动画时可以直接用它。
     */
    @Nullable
    public net.objmeshlib.api.anim.AnimationResource embeddedAnimation() {
        return this.embeddedAnimation;
    }

    /** 是否带可用的内嵌动画。 */
    public boolean hasAnimation() {
        return this.embeddedAnimation != null && !this.embeddedAnimation.clips().isEmpty();
    }

    /** 来源 OBJ 的 ResourceLocation（缓存 key）。 */
    public ResourceLocation source() {
        return this.source;
    }

    /** 交错顶点数据，只读视图：请勿写入。 */
    public float[] vertices() {
        return this.vertices;
    }

    public List<ObjMaterialGroup> groups() {
        return this.groups;
    }

    public ObjBounds bounds() {
        return this.bounds;
    }

    public Stats stats() {
        return this.stats;
    }

    /** 顶点数量。 */
    public int vertexCount() {
        return this.vertices.length / STRIDE_FLOATS;
    }

    /**
     * 空网格（真实存在但零顶点的模型）：没有顶点也没有分组，
     * 渲染器遇到它会安静地什么都不画。
     */
    public static ObjGeometry empty(ResourceLocation source) {
        return new ObjGeometry(source, new float[0], List.of(), ObjBounds.EMPTY, new Stats(0, 0, 0, 0, 0, 0), null, false, null);
    }

    /**
     * missing model：id 不存在 / 文件缺失 / 解析失败时的占位（几何上等同空网格，
     * 但 {@link #isMissing()} 为 true，供使用方区分「模型真的是空的」和「加载失败」）。
     */
    public static ObjGeometry missing(ResourceLocation source) {
        return new ObjGeometry(source, new float[0], List.of(), ObjBounds.EMPTY, new Stats(0, 0, 0, 0, 0, 0), null, true, null);
    }

    /** 是否为本库生成的 missing model 占位。 */
    public boolean isMissing() {
        return this.missing;
    }

    /** 所有分组的三角形总数。 */
    public int triangleCount() {
        int sum = 0;
        for (ObjMaterialGroup group : this.groups) {
            sum += group.triangleCount();
        }
        return sum;
    }

    /** 第 index 个顶点在 {@link #vertices()} 中的起始下标。 */
    public int vertexOffset(int index) {
        return index * STRIDE_FLOATS;
    }

    /** 读取顶点（调试 / 拾取用；渲染热路径请直接访问 {@link #vertices()}）。 */
    public Vertex vertex(int index) {
        int o = vertexOffset(index);
        return new Vertex(
                new Vector3f(this.vertices[o], this.vertices[o + 1], this.vertices[o + 2]),
                new Vector3f(this.vertices[o + 3], this.vertices[o + 4], this.vertices[o + 5]),
                new Vector2f(this.vertices[o + 6], this.vertices[o + 7])
        );
    }

    /** 网格中被引用到的骨骼名（不含 {@code null} 分组）。 */
    public Set<String> boneNames() {
        Set<String> set = new java.util.LinkedHashSet<>();
        for (ObjMaterialGroup group : this.groups) {
            if (group.boneName() != null) {
                set.add(group.boneName());
            }
        }
        return Set.copyOf(set);
    }

    /** 按名称查找分组，找不到返回 {@code null}。 */
    @Nullable
    public ObjMaterialGroup groupByName(String name) {
        for (ObjMaterialGroup group : this.groups) {
            if (group.name().equals(name)) {
                return group;
            }
        }
        return null;
    }

    /** 便捷方法：把全部三角形索引拼成一个大数组（构建单一 VBO 时使用）。 */
    public int[] collectTriangleIndices() {
        int[] out = new int[triangleCount() * 3];
        int p = 0;
        for (ObjMaterialGroup group : this.groups) {
            for (int i : group.triangleIndices()) {
                out[p++] = i;
            }
        }
        return out;
    }

    /** 分组包围盒缓存。顶点数据本身不可变，这里只缓存派生结果，因此并发读安全。 */
    private final java.util.Map<Integer, ObjBounds> groupBounds = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 单个分组的轴对齐包围盒（按三角形索引实际引用的顶点算，不掺其它分组）。
     *
     * <p>挂点编辑器需要「让某个分组绕它自己的中心旋转」，而整模 {@link #bounds()} 会把
     * 相邻四肢的顶点也算进去，导致中心偏到手掌；这里给的是分组级精确值。
     *
     * @param groupIndex {@link #groups()} 的下标
     * @return 下标越界或该分组没有三角形时返回 {@link ObjBounds#EMPTY}
     */
    public ObjBounds boundsOfGroup(int groupIndex) {
        if (groupIndex < 0 || groupIndex >= this.groups.size()) {
            return ObjBounds.EMPTY;
        }
        ObjBounds cached = this.groupBounds.get(groupIndex);
        if (cached != null) {
            return cached;
        }
        ObjBounds computed = computeGroupBounds(this.groups.get(groupIndex));
        this.groupBounds.put(groupIndex, computed);
        return computed;
    }

    /** 同 {@link #boundsOfGroup(int)}，按分组名查找（重名取第一个）。 */
    public ObjBounds boundsOfGroup(String name) {
        for (int i = 0; i < this.groups.size(); i++) {
            if (this.groups.get(i).name().equals(name)) {
                return boundsOfGroup(i);
            }
        }
        return ObjBounds.EMPTY;
    }

    private ObjBounds computeGroupBounds(ObjMaterialGroup group) {
        int[] indices = group.triangleIndices();
        if (indices.length == 0) {
            return ObjBounds.EMPTY;
        }
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (int index : indices) {
            int o = vertexOffset(index);
            float x = this.vertices[o];
            float y = this.vertices[o + 1];
            float z = this.vertices[o + 2];
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }
        return new ObjBounds(new Vector3f(minX, minY, minZ), new Vector3f(maxX, maxY, maxZ));
    }

    /** 收集去重后的材质列表，供外部预热 RenderType / 纹理。 */
    public List<ObjMaterial> distinctMaterials() {
        List<ObjMaterial> out = new ObjectArrayList<>();
        for (ObjMaterialGroup group : this.groups) {
            if (!out.contains(group.material())) {
                out.add(group.material());
            }
        }
        return out;
    }

    @Override
    public String toString() {
        return "ObjGeometry{" + this.source + ", verts=" + vertexCount() + ", tris=" + triangleCount()
                + ", groups=" + this.groups.size() + '}';
    }

    /** 单个顶点的拷贝视图。 */
    public record Vertex(Vector3f position, Vector3f normal, Vector2f uv) {
    }

    /**
     * 解析过程的统计信息，便于外部做性能排查与日志。
     *
     * @param rawFaces       OBJ 中的面数量（三角化前）
     * @param rawPolygons    非三角形（n&gt;3）的多边形数量
     * @param triangles      三角化后的三角形数量
     * @param uniqueVertices 去重后的顶点数量
     * @param reusedVertices 因去重而被复用的顶点次数合计
     * @param materialCount  MTL 中定义的材料数量
     */
    public record Stats(int rawFaces, int rawPolygons, int triangles, int uniqueVertices, int reusedVertices, int materialCount) {
    }
}
