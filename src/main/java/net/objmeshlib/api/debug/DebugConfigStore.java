package net.objmeshlib.api.debug;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 调试变换的注册表 + 磁盘持久化。
 *
 * <p>键的约定：{@code "modid:名字"}（也接受 {@link ResourceLocation}）。
 * 外部调试 UI 有两种接入方式，二选一即可：
 * <ol>
 *     <li><b>直接写 {@link DebugTransform}</b>：{@code store.getOrCreate(key).setRotation(...)}，
 *         之后调用 {@link #requestSave()} 异步落盘。适合「调好就存」的流程。</li>
 *     <li><b>注册实时供给</b>：{@code store.registerLiveProvider(key, () -> ui.current())}，
 *         每帧读取，不写文件。适合「拖动滑杆实时预览」。</li>
 * </ol>
 * 渲染侧统一通过 {@link #resolve(String)} 取值，实时供给优先于持久化值。
 */
public final class DebugConfigStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String FILE_NAME = "objmeshlib_debug_transforms.json";

    private final Map<String, DebugTransform> stored = new ConcurrentHashMap<>();
    private final Map<String, Supplier<IDebugTransform>> live = new ConcurrentHashMap<>();
    private final Path configFile;
    private volatile boolean dirty = false;
    private volatile boolean loadAttempted = false;

    public DebugConfigStore(Path configDir) {
        this.configFile = configDir.resolve(FILE_NAME);
    }

    /** 取（或创建）某个键的可变调试变换。 */
    public DebugTransform getOrCreate(String key) {
        ensureLoaded();
        return this.stored.computeIfAbsent(key, k -> new DebugTransform());
    }

    public DebugTransform getOrCreate(ResourceLocation key) {
        return getOrCreate(key.toString());
    }

    /** 已存在的键的只读获取；不存在返回 {@code null}（不会创建，适合每帧渲染路径）。 */
    @Nullable
    public DebugTransform peek(String key) {
        ensureLoaded();
        return this.stored.get(key);
    }

    /**
     * 渲染侧入口：实时供给 &gt; 持久化值 &gt; 恒等。
     * 永不返回 null，因此调用方可以直接 {@code transform.apply(poseStack)}。
     */
    public IDebugTransform resolve(String key) {
        Supplier<IDebugTransform> provider = this.live.get(key);
        if (provider != null) {
            IDebugTransform t = provider.get();
            if (t != null) {
                return t;
            }
        }
        DebugTransform t = this.stored.get(key);
        return t == null ? IDebugTransform.identity() : t;
    }

    public IDebugTransform resolve(ResourceLocation key) {
        return resolve(key.toString());
    }

    /** 注册实时供给（例如来自游戏内调试面板的每帧数值）。 */
    public void registerLiveProvider(String key, Supplier<IDebugTransform> provider) {
        if (provider == null) {
            this.live.remove(key);
        } else {
            this.live.put(key, provider);
        }
    }

    public void unregisterLiveProvider(String key) {
        this.live.remove(key);
    }

    /** 覆盖持久化值（复制一份，避免外部继续改动导致状态与文件不一致）。 */
    public void put(String key, IDebugTransform transform) {
        ensureLoaded();
        this.stored.computeIfAbsent(key, k -> new DebugTransform()).copyFrom(transform);
        this.dirty = true;
    }

    public void reset(String key) {
        DebugTransform t = this.stored.get(key);
        if (t != null) {
            t.reset();
            this.dirty = true;
        }
        this.live.remove(key);
    }

    public void resetAll() {
        this.stored.values().forEach(DebugTransform::reset);
        this.live.clear();
        this.dirty = true;
    }

    public Set<String> keys() {
        ensureLoaded();
        Set<String> out = new LinkedHashSet<>(new TreeMap<>(this.stored).keySet());
        out.addAll(this.live.keySet());
        return out;
    }

    public boolean isDirty() {
        return this.dirty;
    }

    /** 标记需要保存；实际写盘放到后台线程，避免卡顿（渲染结束时由内部调用）。 */
    public void requestSave() {
        this.dirty = true;
    }

    /** 立即（同步）写盘；一般在游戏关闭或调试面板点「保存」时调用。 */
    public synchronized void save() {
        Map<String, JsonObject> snapshot = new TreeMap<>();
        this.stored.forEach((k, v) -> snapshot.put(k, v.toJson()));
        try {
            Path parent = this.configFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            // 先写临时文件再原子替换，避免崩溃时把配置写成半截
            Path tmp = this.configFile.resolveSibling(this.configFile.getFileName() + ".tmp");
            try (BufferedWriter w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(snapshot, w);
            }
            Files.move(tmp, this.configFile, StandardCopyOption.REPLACE_EXISTING);
            this.dirty = false;
        } catch (Exception e) {
            // 配置写失败不应影响游戏，只打印
            net.objmeshlib.internal.util.ObjLog.warn("写入调试配置失败: {}", this.configFile, e);
        }
    }

    /** 从磁盘读回；文件缺失或损坏时保持当前值不变。 */
    public synchronized void load() {
        if (!Files.isRegularFile(this.configFile)) {
            return;
        }
        try (BufferedReader r = Files.newBufferedReader(this.configFile, StandardCharsets.UTF_8)) {
            JsonElement root = JsonParser.parseReader(r);
            if (!root.isJsonObject()) {
                return;
            }
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject().entrySet()) {
                if (entry.getValue().isJsonObject()) {
                    getOrCreate(entry.getKey()).fromJson(entry.getValue().getAsJsonObject());
                }
            }
        } catch (Exception e) {
            net.objmeshlib.internal.util.ObjLog.warn("读取调试配置失败: {}", this.configFile, e);
        }
    }

    private void ensureLoaded() {
        if (!this.loadAttempted) {
            this.loadAttempted = true;
            load();
        }
    }

    /** 供内部导出当前状态（调试日志 / 外部面板初始化）。 */
    public JsonObject exportSnapshot() {
        JsonObject o = new JsonObject();
        this.stored.forEach((k, v) -> o.add(k, v.toJson()));
        return o;
    }
}
