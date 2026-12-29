package net.objmeshlib.internal.bb;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.objmeshlib.api.render.ObjTextureFilter;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.load.IModelTextures;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jetbrains.annotations.ApiStatus;

/**
 * {@code .bbmodel} 内嵌贴图的登记表（内部实现）。
 *
 * <h2>为什么必须有这一层</h2>
 * 实测样本（Blockbench free 格式工程文件）里 {@code textures[]} 的
 * {@code namespace} 与 {@code path} 全为空、{@code internal:true}，像素只以
 * {@code source:"data:image/png;base64,..."} 的形式存在。也就是说贴图根本不在
 * 资源包里，原版 {@code TextureManager} 按路径永远加载不到；不解码内嵌数据，
 * 所有 bbmodel 只会得到一套白模。
 *
 * <h2>做法</h2>
 * 解析阶段把 base64 解成 PNG 字节，挂一个合成 id
 * （{@code objmeshlib:bb/<模型哈希>/<序号>-<ascii 名>}）写进
 * {@link net.objmeshlib.api.mesh.ObjMaterial#colorTexture()}；渲染阶段（必须是
 * 渲染线程）再用 {@link EmbeddedTexture} 注册进原版 {@code TextureManager}。
 * 之后 {@code RenderType} / VBO / 装箱那条链一行都不用改——贴图 id 对它们来说
 * 和.resource-pack 里的普通纹理没有区别。
 *
 * <h2>为什么要留字节而不是只留一次性的 NativeImage</h2>
 * 原版 {@code TextureManager} 自身也是一个重载监听器：F3+T 时它会对
 * {@code byPath} 里的每个纹理调 {@code reset → load}，我们的纹理会在那一刻
 * 重新解码上传。所以字节必须跨重载存活（PNG 压缩态，通常几十 KB～几 MB），
 * 不能上传完就丢。真正不再被任何网格引用的 id 由 {@link #prune} 回收。
 *
 * <h2>线程</h2>
 * {@link #resolve} 在重载的准备线程或命令线程调用（只写 {@link Map}，不碰 GL）；
 * {@link #install} / {@link #prune} / {@link #clear} 会创建或释放 GL 对象，
 * 必须在渲染线程调用（调用方是 {@code MeshManagerImpl#apply}）。
 */
@ApiStatus.Internal
public final class BbTextureStore implements IModelTextures {
    /** 合成贴图所在的目录前缀，便于和真正的资源包纹理区分。 */
    private static final String PREFIX = "bb/";

    /** 内嵌贴图 id → PNG 字节；跨重载保留，理由见类注释。 */
    private final Map<ResourceLocation, byte[]> embedded = new ConcurrentHashMap<>();
    /** 已经注册进 {@code TextureManager} 的 id（避免每次重载重复解码上传）。 */
    private final Set<ResourceLocation> installed = ConcurrentHashMap.newKeySet();

    /**
     * 是否可能有「已登记字节、但还没注册进 {@code TextureManager}」的内嵌贴图。
     * 解析线程置位，渲染线程安装后清除；只是快速判断，真正依据仍是 {@link #embedded} 与 {@link #installed}。
     */
    private volatile boolean pendingInstall;

    /**
     * 解析期：把一条 {@code textures[]} 记录换算成可用的贴图 id。
     *
     * @param modelSource 模型自身的 id，用来生成互不冲突的合成路径
     * @param index       该贴图在 {@code textures[]} 里的下标
     * @param textureJson 贴图对象；{@code null}（面引用了越界下标）时返回 {@code null}
     * @return 贴图 id；{@code null} 表示没有任何可用贴图，调用方按无纹理处理（走白图）
     */
    @Nullable
    public ResourceLocation resolve(@Nullable ResourceLocation modelSource, int index, @Nullable JsonObject textureJson) {
        if (textureJson == null) {
            return null;
        }
        ResourceLocation byPath = resourcePackId(textureJson);
        if (byPath != null) {
            // 工程已经和资源包联动：优先吃现成路径，省一次解码 + 注册，也自动跟随资源包重载
            return byPath;
        }
        byte[] png = decodeDataUrl(textureJson.get("source") == null ? null : textureJson.get("source").getAsString());
        if (png == null) {
            return null;
        }
        ResourceLocation id = syntheticId(modelSource, index, textureJson);
        embedded.put(id, png);
        this.pendingInstall = true;
        return id;
    }

    /**
     * 把尚未注册的 {@code textures[]} 条目登记进原版纹理管理器（渲染线程）。
     *
     * @return 本次新注册的数量
     */
    public int install(@Nullable TextureManager manager) {
        if (manager == null) {
            return 0;
        }
        // 先清标记再扫描：扫描期间解析线程新登记的贴图会重新置位，不会被漏掉
        this.pendingInstall = false;
        if (embedded.isEmpty()) {
            return 0;
        }
        int added = 0;
        for (Map.Entry<ResourceLocation, byte[]> entry : embedded.entrySet()) {
            if (installed.add(entry.getKey())) {
                // register 内部会立刻调用 load()，SimpleTexture 自己处理「非渲染线程 → recordRenderCall」
                manager.register(entry.getKey(), new EmbeddedTexture(entry.getKey(), entry.getValue()));
                added++;
            }
        }
        if (added > 0) {
            ObjLog.debug("bbmodel 内嵌贴图：新注册 {} 个，累计 {} 个", added, embedded.size());
        }
        return added;
    }

    /**
     * 是否有尚未注册进纹理管理器的内嵌贴图（任意线程可查，不碰 GL）。
     * 供懒加载与绘制前的补装判断，避免每帧遍历。
     */
    public boolean hasPendingInstall() {
        if (!this.pendingInstall) {
            return false;
        }
        for (ResourceLocation id : embedded.keySet()) {
            if (!installed.contains(id)) {
                return true;
            }
        }
        this.pendingInstall = false;
        return false;
    }

    /** 释放不再被 {@code live} 引用的贴图（渲染线程）；仍在用的条目原样保留。 */
    public void prune(@Nullable TextureManager manager, Collection<ResourceLocation> live) {
        if (embedded.isEmpty()) {
            return;
        }
        Set<ResourceLocation> keep = Set.copyOf(live);
        for (ResourceLocation id : embedded.keySet()) {
            if (keep.contains(id)) {
                continue;
            }
            embedded.remove(id);
            if (installed.remove(id) && manager != null) {
                manager.release(id);
            }
        }
    }

    /** 丢弃全部内嵌贴图并通知纹理管理器释放（渲染线程；{@code manager} 可为 null）。 */
    public void clear(@Nullable TextureManager manager) {
        for (ResourceLocation id : installed) {
            if (manager != null) {
                manager.release(id);
            }
        }
        installed.clear();
        embedded.clear();
    }

    /**
     * 查询已登记的内嵌 PNG 字节；没有该 id 时返回 {@code null}。
     * 供离线校验台判断「合成 id 是否对应有效内嵌贴图」，避免把 bbmodel 内嵌贴图
     * 误报成 {@code texture_missing}。
     */
    @Nullable
    public byte[] bytesOf(ResourceLocation id) {
        return id == null ? null : this.embedded.get(id);
    }

    public int embeddedCount() {
        return embedded.size();
    }

    /**
     * {@link IModelTextures} 入口：登记一份内存 PNG 字节，返回合成贴图 id。
     * id 含字节内容哈希，同一张图跨重载得到同一个键，不会重复堆积。
     */
    @Override
    @Nullable
    public ResourceLocation put(@Nullable ResourceLocation modelSource, @Nullable String suggestedName, byte[] pngBytes) {
        if (pngBytes == null || pngBytes.length < 8
                || (pngBytes[0] & 0xFF) != 0x89 || pngBytes[1] != 'P' || pngBytes[2] != 'N' || pngBytes[3] != 'G') {
            ObjLog.warn("登记的贴图不是合法 PNG（{} 字节），已忽略", pngBytes == null ? 0 : pngBytes.length);
            return null;
        }
        String bucket = modelSource == null ? "unknown"
                : Integer.toString(Math.abs(modelSource.toString().hashCode()), 36);
        String name = ascii(suggestedName == null ? "" : suggestedName, 40);
        if (name.isEmpty()) {
            name = "tex";
        }
        // 内容短哈希：同模型同名但像素不同的两张图不会互相覆盖
        String digest = Long.toString(
                java.util.Arrays.hashCode(pngBytes) & 0xFFFFFFFFL, 16);
        ResourceLocation id = ObjMeshLib.owned(PREFIX + bucket + "/" + name + "-" + digest);
        embedded.put(id, pngBytes);
        this.pendingInstall = true;
        return id;
    }

    /**
     * 把磁盘上的外置 PNG 登记为合成贴图 id（开发期 {@code /objpreview} 同目录贴图用）。
     * 像素进内嵌表，渲染线程经 {@link #install} 注册进原版纹理管理器。
     */
    @Nullable
    public ResourceLocation registerExternal(java.nio.file.Path pngFile) {
        if (pngFile == null || !java.nio.file.Files.isRegularFile(pngFile)) {
            return null;
        }
        try {
            byte[] png = java.nio.file.Files.readAllBytes(pngFile);
            if (png.length < 8 || (png[0] & 0xFF) != 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') {
                ObjLog.warn("外置贴图不是 PNG：{}", pngFile);
                return null;
            }
            String bucket = Integer.toString(Math.abs(pngFile.toAbsolutePath().toString().hashCode()), 36);
            String name = ascii(pngFile.getFileName().toString(), 40);
            ResourceLocation id = ObjMeshLib.owned(PREFIX + "ext/" + bucket + "/" + name);
            byte[] previous = embedded.put(id, png);
            if (!java.util.Arrays.equals(previous, png)) {
                // 同一路径的新像素必须重新上传；TextureManager.register 会释放旧纹理。
                installed.remove(id);
                this.pendingInstall = true;
            }
            return id;
        } catch (IOException e) {
            ObjLog.warn("读取外置贴图失败 {}：{}", pngFile, e.toString());
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /**
     * {@code namespace} + {@code path} 都填了、且路径本身能当资源 id 用时，直接走资源包。
     *
     * <p>Blockbench 在「链接到资源包」的工程里会把 path 写成
     * {@code assets/<ns>/textures/entity/x.png} 这类磁盘相对路径，因此这里额外剥掉
     * {@code assets/<ns>/} 前缀；剥完仍然要求是 png，否则宁可退回内嵌。
     */
    @Nullable
    private static ResourceLocation resourcePackId(JsonObject textureJson) {
        if (!bool(textureJson, "internal", true)) {
            // 非 internal 的工程贴图一定落在磁盘 / 资源包里
            return null;
        }
        String namespace = text(textureJson, "namespace", "");
        String path = text(textureJson, "path", "");
        if (namespace.isEmpty() || path.isEmpty()) {
            return null;
        }
        String normalized = path.replace('\\', '/').toLowerCase(Locale.ROOT);
        int cut = normalized.indexOf("/textures/");
        if (normalized.startsWith("assets/" + namespace + "/")) {
            normalized = normalized.substring(("assets/" + namespace + "/").length());
        } else if (cut >= 0) {
            normalized = normalized.substring(cut + 1);
        }
        if (!normalized.endsWith(".png")
                || !ResourceLocation.isValidNamespace(namespace)
                || !ResourceLocation.isValidPath(normalized)) {
            return null;
        }
        return ResourceLocation.fromNamespaceAndPath(namespace, normalized);
    }

    /** 解 {@code data:image/png;base64,...}；不是 data URL 或解不出来都返回 null。 */
    @Nullable
    private static byte[] decodeDataUrl(@Nullable String source) {
        if (source == null || !source.startsWith("data:")) {
            return null;
        }
        int comma = source.indexOf(',');
        if (comma < 0) {
            return null;
        }
        String meta = source.substring(0, comma).toLowerCase(Locale.ROOT);
        if (!meta.contains("base64")) {
            ObjLog.debug("bbmodel 贴图用了非 base64 的 data URL（{}），已忽略", meta);
            return null;
        }
        try {
            // MIME 解码器容忍换行与填充空格；Blockbench 偶尔会把长 base64 折行
            byte[] png = Base64.getMimeDecoder().decode(source.substring(comma + 1));
            if (png.length < 8 || (png[0] & 0xFF) != 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') {
                ObjLog.warn("bbmodel 内嵌贴图不是 PNG（{} 字节），已忽略", png.length);
                return null;
            }
            return png;
        } catch (IllegalArgumentException e) {
            ObjLog.warn("bbmodel 内嵌贴图 base64 解码失败：{}", e.toString());
            return null;
        }
    }

    /** {@code objmeshlib:bb/<模型哈希>/<序号>-<ascii 名>}；名字里的非 ASCII 一律降级为下划线。 */
    private static ResourceLocation syntheticId(@Nullable ResourceLocation modelSource, int index, JsonObject textureJson) {
        String bucket = modelSource == null ? "unknown" : Integer.toString(Math.abs(modelSource.toString().hashCode()), 36);
        String name = ascii(text(textureJson, "name", ""), 40);
        if (name.isEmpty()) {
            name = "tex" + index;
        }
        return ObjMeshLib.owned(PREFIX + bucket + "/" + index + "-" + name);
    }

    /** 只留 {@code [a-z0-9._-]}，其余压成单个下划线；ResourceLocation 只接受这一小撮字符。 */
    private static String ascii(String raw, int limit) {
        StringBuilder out = new StringBuilder(Math.min(raw.length(), limit));
        boolean pendingUnderscore = false;
        for (int i = 0; i < raw.length() && out.length() < limit; i++) {
            char c = Character.toLowerCase(raw.charAt(i));
            boolean ok = c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '.' || c == '_' || c == '-';
            if (ok) {
                if (pendingUnderscore && out.length() > 0) {
                    out.append('_');
                }
                pendingUnderscore = false;
                out.append(c);
            } else {
                pendingUnderscore = out.length() > 0;
            }
        }
        while (out.length() > 0 && out.charAt(out.length() - 1) == '_') {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    @Nullable
    private static String text(JsonObject o, String key, @Nullable String fallback) {
        var e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : fallback;
    }

    private static boolean bool(JsonObject o, String key, boolean fallback) {
        var e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsBoolean() : fallback;
    }

    /**
     * 从内存里的 PNG 字节加载的纹理。
     *
     * <p>继承 {@link SimpleTexture} 只为复用它的 GL 上传与滤波逻辑（含
     * 「不在渲染线程就 {@code RenderSystem.recordRenderCall}」的兜底），
     * 因此只把取图那一步换成解码内嵌数据；{@code TextureManager} 重载时的
     * {@code reset → load} 会自然再走一遍这里。
     */
    private static final class EmbeddedTexture extends SimpleTexture {
        private final byte[] png;

        EmbeddedTexture(ResourceLocation id, byte[] png) {
            super(id);
            this.png = png;
        }

        @Override
        protected TextureImage getTextureImage(ResourceManager ignored) {
            try {
                // metadata 传 null：默认仍是 NEAREST + REPEAT（像素风）。
                // 若 ObjTextureFilter.generateMipmaps() 打开，upload 后由 load 覆写滤波。
                return new TextureImage(null, NativeImage.read(new ByteArrayInputStream(png)));
            } catch (IOException | RuntimeException e) {
                return new TextureImage(e instanceof IOException io ? io : new IOException(e));
            }
        }

        @Override
        public void load(ResourceManager resourceManager) throws IOException {
            super.load(resourceManager);
            if (ObjTextureFilter.generateMipmaps()) {
                bind();
                GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
            }
            // 默认开关关闭时 apply 仍写 NEAREST，与历史行为一致；打开 mipmap/各向异性时才改变观感
            ObjTextureFilter.apply(this);
        }
    }
}
