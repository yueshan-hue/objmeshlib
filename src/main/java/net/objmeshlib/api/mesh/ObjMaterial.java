package net.objmeshlib.api.mesh;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FastColor;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * MTL 材质的不可变快照。
 *
 * <p>只保留渲染数学真正会用到的字段（Kd/Ks/Ns/d + 贴图），其余 MTL 项（Ka、Ns 之外的照明参数、
 * 透视贴花等）在解析阶段被丢弃，避免把整份 MTL 规范搬进运行时。
 *
 * <p>贴图不参与“加载”，只记录 {@link ResourceLocation}；真正的 GL 绑定由原版
 * {@code TextureManager} 在 {@code RenderType} 状态里惰性完成，因此重载时会自动释放。
 */
public final class ObjMaterial {
    /** OBJ 里没有 usemtl / mtl 文件缺失时使用的兜底材质（纯白、无贴图）。 */
    public static final ObjMaterial MISSING = new ObjMaterial(
            "missing", new Vector4f(1.0F, 1.0F, 1.0F, 1.0F), new Vector4f(0.0F, 0.0F, 0.0F, 1.0F),
            0.0F, 1.0F, null, null, false
    );

    private final String name;
    private final Vector4f diffuse;      // Kd
    private final Vector4f specular;     // Ks
    private final float shininess;       // Ns
    private final float alpha;           // d（1 - Tr）
    @Nullable
    private final ResourceLocation colorTexture;   // map_Kd
    @Nullable
    private final ResourceLocation bumpTexture;    // map_Bump / bmap
    private final boolean doubleSided;   // 由 ObjParseOptions.doubleSided 或材质遮罩推导

    public ObjMaterial(
            String name,
            Vector4f diffuse,
            Vector4f specular,
            float shininess,
            float alpha,
            @Nullable ResourceLocation colorTexture,
            @Nullable ResourceLocation bumpTexture,
            boolean doubleSided
    ) {
        this.name = name;
        this.diffuse = new Vector4f(diffuse);
        this.specular = new Vector4f(specular);
        this.shininess = shininess;
        this.alpha = alpha;
        this.colorTexture = colorTexture;
        this.bumpTexture = bumpTexture;
        this.doubleSided = doubleSided;
    }

    public String name() {
        return this.name;
    }

    public Vector4f diffuse() {
        return new Vector4f(this.diffuse);
    }

    public Vector4f specular() {
        return new Vector4f(this.specular);
    }

    public float shininess() {
        return this.shininess;
    }

    /** 不透明度，0 全透明、1 不透明。 */
    public float alpha() {
        return this.alpha;
    }

    @Nullable
    public ResourceLocation colorTexture() {
        return this.colorTexture;
    }

    @Nullable
    public ResourceLocation bumpTexture() {
        return this.bumpTexture;
    }

    public boolean hasColorTexture() {
        return this.colorTexture != null;
    }

    /** 是否需要关闭背面剔除（双面模型）。 */
    public boolean doubleSided() {
        return this.doubleSided;
    }

    /** 半透明材质需要走 translucent 通道。 */
    public boolean translucent() {
        return this.alpha < 0.999F;
    }

    /**
     * 生成一个只改双面标记的副本（本对象不可变）。
     * 用于 {@code ObjParseOptions.doubleSided()} 或外部临时强制双面。
     */
    public ObjMaterial withDoubleSided(boolean doubleSided) {
        return this.doubleSided == doubleSided
                ? this
                : new ObjMaterial(this.name, this.diffuse, this.specular, this.shininess, this.alpha,
                this.colorTexture, this.bumpTexture, doubleSided);
    }

    /** 生成一个替换漫反射色的副本，供外部做队伍色 / 染色。 */
    public ObjMaterial withDiffuse(Vector4f diffuse) {
        return new ObjMaterial(this.name, diffuse, this.specular, this.shininess, this.alpha,
                this.colorTexture, this.bumpTexture, this.doubleSided);
    }

    /**
     * Kd 转 ARGB，用作顶点色：
     * 无贴图时它就是物体颜色；有贴图时原版着色器会把顶点色与纹理相乘，
     * 因此这里刻意忽略 Kd（避免贴图整体偏色），只保留 alpha。
     */
    public int vertexColorARGB(boolean hasTexture) {
        float r = hasTexture ? 1.0F : this.diffuse.x;
        float g = hasTexture ? 1.0F : this.diffuse.y;
        float b = hasTexture ? 1.0F : this.diffuse.z;
        int a = (int) (Math.clamp(this.alpha, 0.0F, 1.0F) * 255.0F);
        int ri = (int) (Math.clamp(r, 0.0F, 1.0F) * 255.0F);
        int gi = (int) (Math.clamp(g, 0.0F, 1.0F) * 255.0F);
        int bi = (int) (Math.clamp(b, 0.0F, 1.0F) * 255.0F);
        return FastColor.ARGB32.color(a, ri, gi, bi);
    }

    /** 归一化后的漫反射方向光颜色，供外部自行做简单光照。 */
    public Vector3f diffuseRgb() {
        return new Vector3f(this.diffuse.x, this.diffuse.y, this.diffuse.z);
    }

    @Override
    public String toString() {
        return "ObjMaterial{" + this.name + ", tex=" + this.colorTexture + ", a=" + this.alpha + '}';
    }
}
