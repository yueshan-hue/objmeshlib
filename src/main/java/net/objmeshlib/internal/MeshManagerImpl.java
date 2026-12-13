package net.objmeshlib.internal;

import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.objmeshlib.api.ObjMeshManager;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.debug.DebugConfigStore;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.mesh.ObjMaterialGroup;
import net.objmeshlib.api.render.ObjMeshRenderer;
import net.objmeshlib.api.render.ObjRenderTypes;
import net.objmeshlib.internal.anim.AnimationJsonLoader;
import net.objmeshlib.internal.bb.BbModelParser;
import net.objmeshlib.internal.bb.BbTextureStore;
import net.objmeshlib.internal.bb.GeoJsonParser;
import net.objmeshlib.internal.gpu.CachedMeshBuffers;
import net.objmeshlib.internal.gpu.MeshBufferManager;
import net.objmeshlib.internal.obj.ObjParser;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.io.BufferedReader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * {@link ObjMeshManager} 的实现，同时是原版资源重载监听器与显存句柄提供者（内部实现）。
 *
 * <h2>三个身份</h2>
 * <ul>
 *     <li>{@link ObjMeshManager}：使用方面向的唯一入口。</li>
 *     <li>{@link SimplePreparableReloadListener}：注册进
 *         {@code RegisterClientReloadListenersEvent}，随原版重载一起走
 *         prepare（解析线程）→ apply（渲染线程）。</li>
 *     <li>{@link ObjMeshRenderer.GpuBuffers}：让渲染 API 不必直接依赖 {@code internal.gpu}。</li>
 * </ul>
 *
 * <h2>为什么要先攒一代再整体换</h2>
 * prepare 阶段把解析结果与装箱缓冲写进 {@link Snapshot}，只有 apply（渲染线程）才替换
 * 当前数据并释放上一代 VBO。这样重载进行中正在渲染的帧仍然读到完整、一致的旧数据，
 * 不会出现「半份新资源包」；也不会因为在 prepare 里调用 {@code computeIfAbsent}
 * 而误复用上一代已经上传过的缓冲。
 *
 * <h2>懒加载与重载的一致性</h2>
 * {@link #geometry(ResourceLocation)} 现场解析到的资源会顺带登记进声明表，
 * 因此下一次重载同样会重新解析它 —— 缓存不会跨资源包版本变脏。
 *
 * <h2>两种网格格式</h2>
 * 声明表按路径后缀分派：{@code .bbmodel} 走 {@link BbModelParser}，其余走 {@link ObjParser}。
 * {@code .bbmodel} 的单位恒为 Blockbench 像素，因此不带选项声明时默认套
 * {@link ObjParseOptions#presetBlockbench()}（ OBJ 则默认 {@link ObjParseOptions#DEFAULT}）。
 *
 * <h2>外部注入（dev 预览通路）</h2>
 * {@link #putLoose(ObjGeometry)} 允许把「不在资源包里的网格」（例如直接从磁盘读的
 * {@code .bbmodel}）塞进当前一代缓存，从而复用同一套装箱 / VBO / RenderType 链路；
 * 它们不参与声明表，因此不会被下一次重载覆盖掉（apply 末尾会重放）。
 */
public final class MeshManagerImpl extends SimplePreparableReloadListener<MeshManagerImpl.Snapshot>
        implements ObjMeshManager, ObjMeshRenderer.GpuBuffers {
    private final Supplier<ResourceManager> resourceSupplier;
    private final MeshBufferManager buffers = new MeshBufferManager();
    private final DebugConfigStore debugStore;

    /** 声明期登记的资源 → 解析选项；贯穿每一次重载。 */
    private final Map<ResourceLocation, ObjParseOptions> declared = new LinkedHashMap<>();
    private final Set<ResourceLocation> declaredAnimations = new LinkedHashSet<>();

    /** 运行期可见的当前一代数据（apply 时整体替换）。 */
    private final Map<ResourceLocation, ObjGeometry> meshes = new ConcurrentHashMap<>();
    private final Map<ResourceLocation, AnimationResource> animations = new ConcurrentHashMap<>();
    private final Set<ResourceLocation> failed = ConcurrentHashMap.newKeySet();

    /** 外部注入的网格（见 {@link #putLoose(ObjGeometry)}），跨重载保留。 */
    private final Map<ResourceLocation, ObjGeometry> loose = new ConcurrentHashMap<>();

    /**
     * bbmodel 内嵌 base64 贴图的登记表。像素不在资源包里，原版 {@code TextureManager}
     * 按路径加载不到，必须由它合成 id 并在渲染线程注册，见 {@link BbTextureStore}。
     */
    private final BbTextureStore bbTextures = new BbTextureStore();

    public MeshManagerImpl(Supplier<ResourceManager> resourceSupplier, DebugConfigStore debugStore) {
        this.resourceSupplier = resourceSupplier;
        this.debugStore = debugStore;
        // 本类是进程内唯一实现，构造即把显存句柄交给渲染 API
        ObjMeshRenderer.installGpuBuffers(this);
    }

    public DebugConfigStore debugStore() {
        return this.debugStore;
    }

    // ------------------------------------------------------------------
    // 声明期
    // ------------------------------------------------------------------

    @Override
    public void declare(ResourceLocation obj) {
        // 传 null 让下方按后缀分派：.bbmodel/.geo.json 套 presetBlockbench（16 像素=1 格、不镜像 Z、不翻 V），
        // 其余（OBJ）套 DEFAULT。若在此直接传 DEFAULT，bbmodel 会以像素单位解析，物品里大得离谱而看不见。
        declare(obj, null);
    }

    @Override
    public synchronized void declare(ResourceLocation obj, ObjParseOptions options) {
        if (options == null) {
            // .bbmodel / .geo.json 的单位恒为 Blockbench 像素，不给选项就按 16 像素 = 1 格解析
            options = (isBbModel(obj) || isGeoModel(obj)) ? ObjParseOptions.presetBlockbench() : ObjParseOptions.DEFAULT;
        }
        this.declared.put(obj, options);
    }

    @Override
    public synchronized void declareAnimation(ResourceLocation animationJson) {
        this.declaredAnimations.add(animationJson);
    }

    @Override
    public synchronized int discoverMeshes(String namespace, String directory) {
        // OBJ / bbmodel / geo.json 一起扫：同一个目录里混放是开发期常态
        return discover(namespace, directory, ".obj", true)
                + discover(namespace, directory, ".bbmodel", true)
                + discover(namespace, directory, ".geo.json", true);
    }

    @Override
    public synchronized int discoverAnimations(String namespace, String directory) {
        return discover(namespace, directory, ".json", false);
    }

    /**
     * 扫描目录并登记。
     *
     * @param suffix   要匹配的文件后缀
     * @param meshes   true 走网格声明，false 走动画声明
     */
    private int discover(String namespace, String directory, String suffix, boolean meshes) {
        if (namespace == null || namespace.isEmpty() || directory == null || directory.isEmpty()) {
            ObjLog.warn("discover 需要非空的 namespace 与 directory（{} / {}）", namespace, directory);
            return 0;
        }
        ResourceManager manager = resources();
        if (manager == null) {
            return 0;
        }
        String prefix = directory.endsWith("/") ? directory.substring(0, directory.length() - 1) : directory;
        String root = firstSegment(prefix);
        // listResources 的 path 参数只到目录的第一段（assets/<ns>/<root>/...），更深层靠谓词过滤
        Collection<ResourceLocation> found = manager.listResources(root,
                rl -> namespace.equals(rl.getNamespace()) && rl.getPath().endsWith(suffix)).keySet();
        int added = 0;
        for (ResourceLocation rl : found) {
            if (!rl.getPath().startsWith(prefix + "/")) {
                continue;
            }
            boolean isNew = meshes ? !this.declared.containsKey(rl) : !this.declaredAnimations.contains(rl);
            if (meshes) {
                declare(rl);
            } else {
                declareAnimation(rl);
            }
            if (isNew) {
                added++;
            }
        }
        ObjLog.debug("discover({}: {}) → 新增 {} 个，候选 {} 个", namespace, prefix, added, found.size());
        return added;
    }

    private static String firstSegment(String path) {
        int slash = path.indexOf('/');
        return slash < 0 ? path : path.substring(0, slash);
    }

    @Override
    public synchronized Set<ResourceLocation> declaredMeshes() {
        return Set.copyOf(this.declared.keySet());
    }

    @Override
    public synchronized Set<ResourceLocation> declaredAnimations() {
        return Set.copyOf(this.declaredAnimations);
    }

    // ------------------------------------------------------------------
    // 运行期读取
    // ------------------------------------------------------------------

    @Override
    @Nullable
    public ObjGeometry geometry(ResourceLocation obj) {
        ObjGeometry cached = this.meshes.get(obj);
        if (cached != null) {
            return cached;
        }
        if (this.failed.contains(obj)) {
            return null;
        }
        // 懒加载：未声明的资源当场解析，并补登记，保证下次重载也会刷新它
        ObjParseOptions declaredOptions = optionsOf(obj);
        ObjParseOptions options = declaredOptions == null
                ? ((isBbModel(obj) || isGeoModel(obj)) ? ObjParseOptions.presetBlockbench() : ObjParseOptions.DEFAULT)
                : declaredOptions;
        ObjGeometry parsed = parseQuietly(obj, options);
        if (parsed == null) {
            return null;
        }
        this.meshes.put(obj, parsed);
        if (declaredOptions == null) {
            declare(obj, options);
        }
        if (this.buffers.isEnabled()) {
            this.buffers.stage(parsed);
        }
        return parsed;
    }

    @Override
    public ObjGeometry geometryOrEmpty(ResourceLocation obj) {
        ObjGeometry geometry = geometry(obj);
        return geometry == null ? ObjGeometry.empty(obj) : geometry;
    }

    @Override
    @Nullable
    public AnimationResource animation(ResourceLocation animationJson) {
        AnimationResource cached = this.animations.get(animationJson);
        if (cached != null) {
            return cached;
        }
        if (this.failed.contains(animationJson)) {
            return null;
        }
        ResourceManager manager = resources();
        if (manager == null) {
            return null;
        }
        try {
            AnimationResource loaded = new AnimationJsonLoader(manager).load(animationJson);
            if (loaded == null) {
                this.failed.add(animationJson);
                return null;
            }
            this.animations.put(animationJson, loaded);
            declareAnimation(animationJson);
            return loaded;
        } catch (Exception e) {
            this.failed.add(animationJson);
            ObjLog.warn("动画资源解析失败 {}: {}", animationJson, e.getMessage());
            return null;
        }
    }

    @Override
    @Nullable
    public synchronized ObjParseOptions optionsOf(ResourceLocation obj) {
        return this.declared.get(obj);
    }

    @Override
    public Collection<ObjGeometry> loadedMeshes() {
        return List.copyOf(this.meshes.values());
    }

    @Override
    public Collection<AnimationResource> loadedAnimations() {
        return List.copyOf(this.animations.values());
    }

    @Override
    public Set<ResourceLocation> failedMeshes() {
        return Set.copyOf(this.failed);
    }

    @Override
    public boolean isLoaded(ResourceLocation obj) {
        return this.meshes.containsKey(obj);
    }

    // ------------------------------------------------------------------
    // GPU 缓存与失效
    // ------------------------------------------------------------------

    @Override
    public void setGpuCacheEnabled(boolean enabled) {
        this.buffers.setEnabled(enabled);
    }

    @Override
    public boolean isGpuCacheEnabled() {
        return this.buffers.isEnabled();
    }

    @Override
    public void invalidateAll() {
        this.buffers.clear();
        this.meshes.clear();
        this.animations.clear();
        this.failed.clear();
        // 外注网格不来自资源包，清了就无法重新解析，直接重放
        for (ObjGeometry geometry : this.loose.values()) {
            this.meshes.put(geometry.source(), geometry);
        }
    }

    @Override
    public void invalidateBuffers() {
        this.buffers.clear();
    }

    @Override
    public int uploadedMeshCount() {
        int n = 0;
        for (CachedMeshBuffers cached : this.buffers.cached()) {
            if (cached.ready()) {
                n++;
            }
        }
        return n;
    }

    @Override
    public long uploadedTriangles() {
        return this.buffers.uploadedTriangles();
    }

    @Override
    public long uploadedBytes() {
        return this.buffers.uploadedBytes();
    }

    // ------------------------------------------------------------------
    // 重载：prepare（解析线程） / apply（渲染线程）
    // ------------------------------------------------------------------

    @Override
    protected Snapshot prepare(ResourceManager manager, ProfilerFiller profiler) {
        Snapshot snapshot = new Snapshot();
        profiler.push("objmeshlib:parse_meshes");
        ObjParser parser = new ObjParser(manager);
        BbModelParser bbParser = new BbModelParser(this.bbTextures);
        for (Map.Entry<ResourceLocation, ObjParseOptions> entry : declarations()) {
            ObjGeometry geometry = parseInto(manager, parser, bbParser, entry.getKey(), entry.getValue());
            if (geometry == null) {
                snapshot.failed.add(entry.getKey());
                continue;
            }
            snapshot.meshes.put(entry.getKey(), geometry);
            if (this.buffers.isEnabled()) {
                // 只装箱（堆外内存），不建 GL 对象；已解析好的网格可跨代复用没有意义，
                // 因为资源包可能已经改了同一个路径的内容
                snapshot.staged.put(entry.getKey(), CachedMeshBuffers.prebuild(geometry));
            }
        }
        profiler.pop();

        profiler.push("objmeshlib:parse_animations");
        AnimationJsonLoader loader = new AnimationJsonLoader(manager);
        for (ResourceLocation rl : animationDeclarations()) {
            try {
                AnimationResource resource = loader.load(rl);
                if (resource == null) {
                    snapshot.failed.add(rl);
                } else {
                    snapshot.animations.put(rl, resource);
                }
            } catch (Exception e) {
                snapshot.failed.add(rl);
                ObjLog.warn("动画资源解析失败 {}: {}", rl, e.getMessage());
            }
        }
        profiler.pop();
        return snapshot;
    }

    private synchronized List<Map.Entry<ResourceLocation, ObjParseOptions>> declarations() {
        return List.copyOf(this.declared.entrySet());
    }

    private synchronized List<ResourceLocation> animationDeclarations() {
        return List.copyOf(this.declaredAnimations);
    }

    @Nullable
    private ObjGeometry parseInto(
            ResourceManager manager,
            ObjParser parser,
            BbModelParser bbParser,
            ResourceLocation obj,
            @Nullable ObjParseOptions options
    ) {
        try {
            ObjGeometry geometry;
            if (isBbModel(obj)) {
                geometry = bbParser.parse(obj, open(manager, obj), options == null ? ObjParseOptions.presetBlockbench() : options);
            } else if (isGeoModel(obj)) {
                GeoJsonParser geoParser = new GeoJsonParser(null);
                geometry = geoParser.parse(obj, open(manager, obj), options == null ? ObjParseOptions.presetBlockbench() : options);
            } else {
                geometry = parser.parse(obj, options == null ? ObjParseOptions.DEFAULT : options);
            }
            if (geometry == null) {
                this.failed.add(obj);
            }
            return geometry;
        } catch (Exception e) {
            this.failed.add(obj);
            ObjLog.warn("网格解析失败 {}: {}", obj, e.toString());
            return null;
        }
    }

    /** bbmodel 走 {@link Reader} 入口；资源缺失时抛错，由 {@link #parseInto} 统一归入失败集。 */
    private static BufferedReader open(ResourceManager manager, ResourceLocation obj) throws java.io.IOException {
        Resource resource = manager.getResource(obj).orElse(null);
        if (resource == null) {
            throw new java.io.FileNotFoundException("资源包里找不到 " + obj);
        }
        return resource.openAsReader();
    }

    private static boolean isBbModel(ResourceLocation obj) {
        return obj.getPath().endsWith(".bbmodel");
    }

    private static boolean isGeoModel(ResourceLocation obj) {
        return obj.getPath().endsWith(".geo.json");
    }

    @Nullable
    private ObjGeometry parseQuietly(ResourceLocation obj, ObjParseOptions options) {
        ResourceManager manager = resources();
        if (manager == null) {
            return null;
        }
        return parseInto(manager, new ObjParser(manager), new BbModelParser(this.bbTextures), obj, options);
    }

    // ------------------------------------------------------------------
    // 外部注入（dev 预览）
    // ------------------------------------------------------------------

    /**
     * 把一份已经解析好的网格塑进当前缓存，并立即装箱。
     *
     * <p>只给内部预览通路（以及需要运行时生成几何的使用方）用：这样外部网格
     * 与资源包网格走同一个 VBO / RenderType / 渲染入口，不必为预览写第二套提交。
     * 同 key 再注入会先释放旧的显存对象。
     */
    public void putLoose(ObjGeometry geometry) {
        ResourceLocation key = geometry.source();
        ObjGeometry old = this.loose.put(key, geometry);
        if (old != null && old != geometry) {
            this.buffers.discard(key);
        }
        this.meshes.put(key, geometry);
        this.failed.remove(key);
        if (this.buffers.isEnabled()) {
            this.buffers.stage(geometry);
        }
    }

    /** 移除外注网格并释放它的显存。 */
    public void removeLoose(ResourceLocation key) {
        this.loose.remove(key);
        this.meshes.remove(key);
        this.buffers.discard(key);
    }

    /** 当前外注的网格 key（只读快照）。 */
    public Collection<ResourceLocation> looseKeys() {
        return List.copyOf(this.loose.keySet());
    }

    @Override
    protected void apply(Snapshot prepared, ResourceManager manager, ProfilerFiller profiler) {
        profiler.push("objmeshlib:apply");
        // 整体替换为新一代：重载后不存在「仍然有效的旧解析结果」
        this.meshes.clear();
        this.meshes.putAll(prepared.meshes);
        this.animations.clear();
        this.animations.putAll(prepared.animations);
        this.failed.clear();
        this.failed.addAll(prepared.failed);
        if (this.buffers.isEnabled()) {
            this.buffers.replaceAll(prepared.staged);
            this.buffers.uploadStaged();
        } else {
            this.buffers.clear();
        }
        ObjRenderTypes.clearCache();
        refreshEmbeddedTextures();
        // 外注网格不在声明表里，整代替换后重新重放，否则重载一次就看不到了
        for (ObjGeometry geometry : this.loose.values()) {
            this.meshes.put(geometry.source(), geometry);
            if (this.buffers.isEnabled()) {
                this.buffers.stage(geometry);
            }
        }
        profiler.pop();
        if (!prepared.meshes.isEmpty() || !prepared.failed.isEmpty()) {
            ObjLog.debug("重载完成：网格 {} 个，动画 {} 个，失败 {} 个",
                    this.meshes.size(), this.animations.size(), this.failed.size());
        }
    }

    /**
     * 把当前代用到的内嵌贴图装进原版纹理管理器，并释放没人用的上一代残留。
     *
     * <p>必须在渲染线程调用（会创建 / 删除 GL 对象）。重载的 {@link #apply} 与 dev 预览
     * 注入外注网格后都走这里，保证「几何先进缓存、贴图同步跟上」。
     */
    public void refreshEmbeddedTextures() {
        net.minecraft.client.renderer.texture.TextureManager textures = Bootstrap.textureManager();
        this.bbTextures.install(textures);
        this.bbTextures.prune(textures, liveTextures());
    }

    /** 当前代所有材质用到的贴图 id，供 {@link BbTextureStore#prune} 判定谁已经没人用了。 */
    private Set<ResourceLocation> liveTextures() {
        Set<ResourceLocation> live = new HashSet<>();
        for (ObjGeometry geometry : this.meshes.values()) {
            for (ObjMaterialGroup group : geometry.groups()) {
                ResourceLocation tex = group.material().colorTexture();
                if (tex != null) {
                    live.add(tex);
                }
            }
        }
        return live;
    }

    /** 内嵌贴图登记表（供 dev 预览在注入外注网格后补装贴图）。 */
    public BbTextureStore bbTextures() {
        return this.bbTextures;
    }

    @Override
    public String getName() {
        return "ObjMeshLib mesh manager";
    }

    // ------------------------------------------------------------------
    // ObjMeshRenderer.GpuBuffers
    // ------------------------------------------------------------------

    @Override
    public boolean has(ResourceLocation source) {
        if (!this.buffers.isEnabled()) {
            return false;
        }
        if (this.buffers.get(source) != null) {
            return true;
        }
        ObjGeometry geometry = this.meshes.get(source);
        return geometry != null && this.buffers.stage(geometry) != null;
    }

    @Override
    public void ensureUploaded(ResourceLocation source) {
        CachedMeshBuffers cached = this.buffers.get(source);
        if (cached == null) {
            return;
        }
        if (cached.isLost()) {
            // GL 对象已被释放（上下文丢失 / 手动 invalidate）：按当前解析结果重新装箱
            ObjGeometry geometry = this.meshes.get(source);
            if (geometry == null) {
                return;
            }
            cached = this.buffers.put(geometry);
            if (cached == null) {
                return;
            }
        }
        this.buffers.uploadNow(cached);
    }

    @Override
    public boolean draw(ResourceLocation source, int groupIndex, ShaderInstance shader, Matrix4f modelView, Matrix4f projection) {
        CachedMeshBuffers cached = this.buffers.get(source);
        return cached != null && cached.drawGroup(groupIndex, shader, modelView, projection);
    }

    @Nullable
    private ResourceManager resources() {
        try {
            return this.resourceSupplier.get();
        } catch (IllegalStateException | NullPointerException e) {
            // Minecraft 实例尚未就绪（例如在模组构造阶段调用）
            return null;
        }
    }

    /** 供 {@code ClientBootstrap} 在游戏退出时落盘调试配置。 */
    public void shutdown() {
        this.buffers.clear();
        this.debugStore.save();
    }

    /** 只读遍历当前缓存条目（调试统计）。 */
    public Collection<CachedMeshBuffers> bufferSnapshot() {
        return this.buffers.cached();
    }

    /** 一次 prepare 的产物；只在 apply 线程被消费。 */
    public static final class Snapshot {
        final Map<ResourceLocation, ObjGeometry> meshes = new LinkedHashMap<>();
        final Map<ResourceLocation, AnimationResource> animations = new LinkedHashMap<>();
        final Map<ResourceLocation, CachedMeshBuffers> staged = new LinkedHashMap<>();
        final Set<ResourceLocation> failed = new LinkedHashSet<>();
    }
}
