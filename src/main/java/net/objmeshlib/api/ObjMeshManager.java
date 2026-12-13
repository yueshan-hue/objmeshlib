package net.objmeshlib.api;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.mesh.ObjGeometry;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Set;

/**
 * 网格 / 动画资源的加载与缓存入口（需求 2「资源管理器」）。
 *
 * <p>通过 {@link ObjMeshLib#meshes()} 取得唯一实例，实现类在
 * {@code net.objmeshlib.internal} 包内，使用方只面向本接口编程。
 *
 * <h2>生命周期</h2>
 * <ol>
 *     <li><b>声明期</b>（模组构造 / {@code RegisterClientReloadListenersEvent} 之前）：
 *         调用 {@link #declare}/{@link #declareAnimation}/{@link #discoverMeshes}
 *         告诉本库要预加载什么。声明的选项会贯穿之后每一次资源重载。</li>
 *     <li><b>准备阶段</b>（原版重载的异步线程）：解析 OBJ+MTL、动画 JSON，产出不可变
 *         {@link ObjGeometry}；此时<b>不碰 GL</b>。</li>
 *     <li><b>应用阶段</b>（渲染线程）：把上一阶段的网格上传为 VBO，并释放上一代的 VBO。</li>
 *     <li><b>运行期</b>：{@link #geometry(ResourceLocation)} 直接命中缓存；
 *         未声明的资源按需懒加载（首次调用会同步解析，因此建议在声明期就登记）。</li>
 * </ol>
 *
 * <h2>失败处理</h2>
 * 单个文件解析失败不会中断重载：该键进入 {@link #failedMeshes()}，
 * {@link #geometry(ResourceLocation)} 返回 {@code null}，渲染侧退化为「什么都不画」。
 */
public interface ObjMeshManager {
    // ------------------------------------------------------------------
    // 声明期
    // ------------------------------------------------------------------

    /**
     * 按后缀自动选默认解析项预加载：{@code .bbmodel}/{@code .geo.json} 用
     * {@link ObjParseOptions#presetBlockbench()}（16 像素 = 1 格），其余（OBJ）用
     * {@link ObjParseOptions#DEFAULT}。要覆盖再走 {@link #declare(ResourceLocation, ObjParseOptions)}。
     */
    void declare(ResourceLocation obj);

    /** 预加载某个 OBJ，并锁定它的解析选项（同一路径重复声明以最后一次为准）。 */
    void declare(ResourceLocation obj, ObjParseOptions options);

    /** 预加载某个动画 JSON（自定义格式，见 {@code AnimationJsonLoader} 的文档）。 */
    void declareAnimation(ResourceLocation animationJson);

    /**
     * 扫描 {@code <namespace>:<directory>} 下所有 {@code .obj} 并逐个 {@link #declare}。
     *
     * @param directory 相对 {@code assets/} 的目录，例如 {@code "models/item"}；不含前导斜杠
     * @return 本次新增声明的数量
     */
    int discoverMeshes(String namespace, String directory);

    /** 同 {@link #discoverMeshes}，但扫描 {@code .json} 动画文件。 */
    int discoverAnimations(String namespace, String directory);

    /** 已声明的 OBJ 集合（只读）。 */
    Set<ResourceLocation> declaredMeshes();

    /** 已声明的动画集合（只读）。 */
    Set<ResourceLocation> declaredAnimations();

    // ------------------------------------------------------------------
    // 运行期读取
    // ------------------------------------------------------------------

    /**
     * 取网格：命中缓存直接返回；未缓存则当场解析（可能触发文件读取）。
     *
     * @return 解析失败或文件不存在时返回 {@code null}
     */
    @Nullable
    ObjGeometry geometry(ResourceLocation obj);

    /** 与 {@link #geometry} 相同，但失败时返回空网格而不是 {@code null}，省去判空。 */
    ObjGeometry geometryOrEmpty(ResourceLocation obj);

    /** 取动画资源；不存在或解析失败返回 {@code null}。 */
    @Nullable
    AnimationResource animation(ResourceLocation animationJson);

    /** 查询某个 OBJ 当前生效的解析选项；未声明返回 {@code null}。 */
    @Nullable
    ObjParseOptions optionsOf(ResourceLocation obj);

    /** 已成功加载的网格（只读快照）。 */
    Collection<ObjGeometry> loadedMeshes();

    /** 已成功加载的动画（只读快照）。 */
    Collection<AnimationResource> loadedAnimations();

    /** 解析失败的资源，供使用方在日志/调试面板里提示。 */
    Set<ResourceLocation> failedMeshes();

    /** 缓存里是否已有该网格（不会触发解析）。 */
    boolean isLoaded(ResourceLocation obj);

    // ------------------------------------------------------------------
    // GPU 缓存与失效
    // ------------------------------------------------------------------

    /**
     * 是否把网格常驻为 VBO（默认开启）。
     * 关闭后 {@code ObjMeshRenderer} 一律走 CPU 提交，兼容需要每帧改顶点的使用方。
     */
    void setGpuCacheEnabled(boolean enabled);

    boolean isGpuCacheEnabled();

    /** 清空网格 + 动画缓存并释放全部 VBO；下一次访问时重新解析。 */
    void invalidateAll();

    /** 只释放 VBO，不丢解析结果（GL 上下文丢失 / 需要重传时）。 */
    void invalidateBuffers();

    /** 当前驻留显存的网格数。 */
    int uploadedMeshCount();

    /** 当前驻留显存的三角形总数。 */
    long uploadedTriangles();

    /** 当前驻留显存的顶点字节数估算值。 */
    long uploadedBytes();
}
