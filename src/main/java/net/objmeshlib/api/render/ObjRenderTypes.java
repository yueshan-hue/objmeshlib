package net.objmeshlib.api.render;

import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.mesh.ObjMaterial;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link ObjMaterial} → {@link RenderType} 的默认映射（API 层，可被
 * {@link ObjRenderOptions.RenderTypeResolver} 整体替换）。
 *
 * <h2>为什么一律选 entity/item 系图层</h2>
 * 原版所有 {@code ENTITY_*} / {@code ITEM_ENTITY_*} 图层都声明了
 * {@code DefaultVertexFormat.NEW_ENTITY + VertexFormat.Mode.QUADS}，与本库顶点布局一致；
 * 而 block/cubemap 系图层用的是 {@code BLOCK} 格式（含 sprite 与矩阵 UV），无法直接喂给 OBJ 顶点。
 *
 * <h2>三档选择</h2>
 * <ul>
 *     <li>不透明（{@code alpha >= 0.999}）：{@link RenderType#entityCutout} /
 *         {@link RenderType#entityCutoutNoCull}。选 cutout 而不是 solid，
 *         因为 OBJ 贴图普遍带镂空（树叶、栅栏、UI 片），cutout 才能正确丢弃 alpha&lt;0.1 的像素。</li>
 *     <li>半透明：{@link RenderType#itemEntityTranslucentCull} /
 *         {@link RenderType#entityTranslucent}（关剔除时）。</li>
 *     <li>双面：走 noCull 变体，等价于关闭 GL 背面剔除。</li>
 * </ul>
 *
 * <h2>无贴图材质</h2>
 * {@code map_Kd} 缺失时回退到本模组自带的 1×1 白图 {@link #WHITE_TEXTURE}，
 * 这样顶点色（MTL 的 Kd）就是最终颜色，也避免原版把「未加载纹理」渲染成粉黑格子。
 *
 * <p>结果按「纹理 + 档位 + 双面」缓存；原版本身的 {@code RenderType} 工厂也是 memoize 的，
 * 这层缓存只是为了省掉每帧的分支判断。资源重载后可
 * {@link #clearCache()}（不涨内存，通常无需调用）。
 */
@OnlyIn(Dist.CLIENT)
public final class ObjRenderTypes {
    /**
     * 本模组自带的 1×1 纯白纹理，供无 {@code map_Kd} 的材质使用。
     *
     * <p>后缀必须写全：实体图层走 {@code SimpleTexture}，它是拿 {@link ResourceLocation}
     * 原样去资源包里开文件（{@code getResourceOrThrow}），不会自动补 {@code .png}，
     * 少写后缀只会得到一条 {@code Failed to load texture} 警告 + 粉黑缺图。
     * 原版自带的纹理 id 同样都是带后缀的，这里保持一致。
     */
    public static final ResourceLocation WHITE_TEXTURE =
            ResourceLocation.fromNamespaceAndPath("objmeshlib", "textures/white.png");

    /** 与 {@link RenderType#translucent()} 判定保持一致的 alpha 阈值。 */
    private static final float OPAQUE_THRESHOLD = 0.999F;

    private static final int KIND_CUTOUT = 0;
    private static final int KIND_CUTOUT_NO_CULL = 1;
    private static final int KIND_TRANSLUCENT_CULL = 2;
    private static final int KIND_TRANSLUCENT = 3;

    /** 默认解析器，直接挂进 {@link ObjRenderOptions.Builder#renderTypeResolver}。 */
    public static final ObjRenderOptions.RenderTypeResolver DEFAULT_RESOLVER = ObjRenderTypes::forMaterial;

    private static final Map<Key, RenderType> CACHE = new ConcurrentHashMap<>();

    private ObjRenderTypes() {
    }

    /** 按材质自身属性取图层（不透明 / 半透明 + 是否双面）。 */
    public static RenderType forMaterial(ObjMaterial material) {
        return forMaterial(material, material.doubleSided());
    }

    /**
     * @param doubleSided 显式指定是否关闭剔除，来自 {@code ObjRenderOptions.doubleSidedOverride()}
     */
    public static RenderType forMaterial(ObjMaterial material, boolean doubleSided) {
        ResourceLocation texture = material.colorTexture() == null ? WHITE_TEXTURE : material.colorTexture();
        boolean translucent = material.alpha() < OPAQUE_THRESHOLD;
        int kind = translucent
                ? (doubleSided ? KIND_TRANSLUCENT : KIND_TRANSLUCENT_CULL)
                : (doubleSided ? KIND_CUTOUT_NO_CULL : KIND_CUTOUT);
        Key key = new Key(texture, kind);
        RenderType cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        RenderType created = switch (kind) {
            // 第二个参数是「是否预编译着色器程序」，原版实体侧一律传 true
            case KIND_CUTOUT -> RenderType.entityCutout(texture);
            case KIND_CUTOUT_NO_CULL -> RenderType.entityCutoutNoCull(texture, true);
            case KIND_TRANSLUCENT_CULL -> RenderType.itemEntityTranslucentCull(texture);
            default -> RenderType.entityTranslucent(texture, true);
        };
        CACHE.put(key, created);
        return created;
    }

    /** 强制不透明通道（外部想做「描边 / 深度预pass」时用）。 */
    public static RenderType solid(@Nullable ResourceLocation texture) {
        return RenderType.entitySolid(texture == null ? WHITE_TEXTURE : texture);
    }

    /** 强制半透明通道。 */
    public static RenderType translucent(@Nullable ResourceLocation texture, boolean doubleSided) {
        ResourceLocation tex = texture == null ? WHITE_TEXTURE : texture;
        return doubleSided ? RenderType.entityTranslucent(tex, true) : RenderType.itemEntityTranslucentCull(tex);
    }

    /** 丢弃缓存的 {@code RenderType} 引用；纹理本身仍由原版 {@code TextureManager} 管理。 */
    public static void clearCache() {
        CACHE.clear();
    }

    public static int cacheSize() {
        return CACHE.size();
    }

    private record Key(ResourceLocation texture, int kind) {
    }
}
