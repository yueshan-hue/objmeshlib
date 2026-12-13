package net.objmeshlib.api;

import org.joml.Vector3f;

import java.util.function.UnaryOperator;

/**
 * OBJ 解析选项（不可变）。用 {@link #builder()} 或 {@link #toBuilder()} 生成。
 *
 * <p>默认值面向「Blockbench 导出的 OBJ 、当作物品模型使用」这一最常见场景：
 * <ul>
 *     <li>{@code convertToMinecraftSpace = true}：OBJ 是 Y-up 右手系（-Z 为前），
 *         Minecraft 同为 Y-up 但 Z 轴约定相反，因此镜像 Z 并翻转三角形绕序，
 *         这样模型正面朝向与原版物品一致，且法线依然指向正确一侧。</li>
 *     <li>{@code flipUvV = true}：OBJ 的 V 原点在左下，原版纹理在左上。</li>
 *     <li>{@code scale = 1}：不做隐式缩放；需要把 16 单位 = 1 格 的导出换算成方块单位时，
 *         用 {@link #presetBlockbench()}。注意 Blockbench 原生导出的 bbmodel / geo.json / java
 *         model 已与 MC 同构，不需镜像 Z 也不需翻 V，presetBlockbench 会自动关掉它们。</li>
 * </ul>
 */
public final class ObjParseOptions {
    /** 全部使用默认值的实例。 */
    public static final ObjParseOptions DEFAULT = new ObjParseOptions(
            1.0F, new Vector3f(), true, true, true, true, false, UnaryOperator.identity()
    );

    /**
     * Blockbench 工程习惯：16 像素单位 + 归一化到 1 格内。
     * <p>适用于 {@code .bbmodel} / {@code .geo.json} / Java model {@code .json}，它们与 Minecraft
     * 共享同一套坐标 (Z 向南) 与 UV (左上原点、V 向下) 约定，因此 {@code convertToMinecraftSpace} 与
     * {@code flipUvV} 均强制为 {@code false}；否则会把已经是 MC 空间的 V 轴再翻一次，导致贴图上下颠倒。
     * <p>若你从 Blockbench 导出为 OBJ，仍然请用 {@link #DEFAULT}（只改 scale）。
     */
    public static ObjParseOptions presetBlockbench() {
        return DEFAULT.toBuilder()
                .scale(1.0F / 16.0F)
                .convertToMinecraftSpace(false)
                .flipUvV(false)
                .build();
    }

    private final float scale;
    private final Vector3f offset;
    private final boolean convertToMinecraftSpace;
    private final boolean flipUvV;
    private final boolean deduplicate;
    private final boolean generateMissingNormals;
    private final boolean doubleSided;
    private final UnaryOperator<String> boneNameResolver;

    private ObjParseOptions(
            float scale,
            Vector3f offset,
            boolean convertToMinecraftSpace,
            boolean flipUvV,
            boolean deduplicate,
            boolean generateMissingNormals,
            boolean doubleSided,
            UnaryOperator<String> boneNameResolver
    ) {
        this.scale = scale;
        this.offset = new Vector3f(offset);
        this.convertToMinecraftSpace = convertToMinecraftSpace;
        this.flipUvV = flipUvV;
        this.deduplicate = deduplicate;
        this.generateMissingNormals = generateMissingNormals;
        this.doubleSided = doubleSided;
        this.boneNameResolver = boneNameResolver;
    }

    public float scale() {
        return this.scale;
    }

    /** 解析后整体平移（单位与 scale 之后的模型空间一致）。 */
    public Vector3f offset() {
        return new Vector3f(this.offset);
    }

    public boolean convertToMinecraftSpace() {
        return this.convertToMinecraftSpace;
    }

    public boolean flipUvV() {
        return this.flipUvV;
    }

    /** 是否按「位置 + 法线 + UV」量化去重顶点（三角形总数不变，只是顶点表变小）。 */
    public boolean deduplicate() {
        return this.deduplicate;
    }

    /** OBJ 缺 {@code vn} 时是否用面法线补全（面法线再按共享位置平均，得到平滑效果）。 */
    public boolean generateMissingNormals() {
        return this.generateMissingNormals;
    }

    /** 强制所有材质双面（关闭剔除）；否则沿用 MTL 推导。 */
    public boolean doubleSided() {
        return this.doubleSided;
    }

    /**
     * 把 OBJ 分组名映射为骨骼名。默认原样返回；
     * 例：模型导出时分组写成 {@code bone_arm}，骨骼叫 {@code arm}，
     * 可以传 {@code s -> s.startsWith("bone_") ? s.substring(5) : s}。
     */
    public UnaryOperator<String> boneNameResolver() {
        return this.boneNameResolver;
    }

    public Builder toBuilder() {
        return new Builder()
                .scale(this.scale)
                .offset(this.offset)
                .convertToMinecraftSpace(this.convertToMinecraftSpace)
                .flipUvV(this.flipUvV)
                .deduplicate(this.deduplicate)
                .generateMissingNormals(this.generateMissingNormals)
                .doubleSided(this.doubleSided)
                .boneNameResolver(this.boneNameResolver);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 链式构造器。 */
    public static final class Builder {
        private float scale = 1.0F;
        private final Vector3f offset = new Vector3f();
        private boolean convertToMinecraftSpace = true;
        private boolean flipUvV = true;
        private boolean deduplicate = true;
        private boolean generateMissingNormals = true;
        private boolean doubleSided = false;
        private UnaryOperator<String> boneNameResolver = UnaryOperator.identity();

        public Builder scale(float scale) {
            this.scale = scale;
            return this;
        }

        public Builder offset(float x, float y, float z) {
            this.offset.set(x, y, z);
            return this;
        }

        public Builder offset(Vector3f offset) {
            return offset(offset.x, offset.y, offset.z);
        }

        public Builder convertToMinecraftSpace(boolean v) {
            this.convertToMinecraftSpace = v;
            return this;
        }

        public Builder flipUvV(boolean v) {
            this.flipUvV = v;
            return this;
        }

        public Builder deduplicate(boolean v) {
            this.deduplicate = v;
            return this;
        }

        public Builder generateMissingNormals(boolean v) {
            this.generateMissingNormals = v;
            return this;
        }

        public Builder doubleSided(boolean v) {
            this.doubleSided = v;
            return this;
        }

        public Builder boneNameResolver(UnaryOperator<String> resolver) {
            this.boneNameResolver = resolver == null ? UnaryOperator.identity() : resolver;
            return this;
        }

        public ObjParseOptions build() {
            return new ObjParseOptions(
                    this.scale, this.offset, this.convertToMinecraftSpace, this.flipUvV,
                    this.deduplicate, this.generateMissingNormals, this.doubleSided, this.boneNameResolver
            );
        }
    }
}
