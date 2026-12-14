package net.objmeshlib.internal.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.mesh.ObjGeometry;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jetbrains.annotations.ApiStatus;

/**
 * VBO 缓存与生命周期管理（内部实现）。
 *
 * <h2>为什么分两步</h2>
 * 原版资源重载分「准备（异步线程）」和「应用（渲染线程）」两段，而创建/删除 GL 对象
 * 只允许在渲染线程发生。因此这里：
 * <ul>
 *     <li>{@link #stage(ObjGeometry)} 在准备线程装箱顶点（纯堆外内存，无 GL 调用）；</li>
 *     <li>{@link #uploadStaged()} 在应用阶段（渲染线程）真正 {@code glGenBuffers} + 上传；</li>
 *     <li>{@link #clear()} 若在非渲染线程被调用，用 {@code RenderSystem.recordRenderCall}
 *         把 {@code glDeleteBuffers} 推迟到下一帧渲染，避免崩溃。</li>
 * </ul>
 *
 * <p>缓存键是 {@link ObjGeometry#source()}（OBJ 的 {@link ResourceLocation}）。
 * 同一网格在缓存里只有一份，多个 {@code ObjInstance} 共用，各自维护自己的动画姿态矩阵。
 */
@ApiStatus.Internal
public final class MeshBufferManager {
    private final Map<ResourceLocation, CachedMeshBuffers> cache = new ConcurrentHashMap<>();
    private volatile boolean enabled = true;

    public boolean isEnabled() {
        return this.enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) {
            clear();
        }
    }

    /**
     * 准备阶段：装箱但不上传。已存在则直接复用旧条目。
     *
     * @return 关闭显存缓存时返回 {@code null}，渲染器据此走 CPU 提交
     */
    @Nullable
    public CachedMeshBuffers stage(ObjGeometry geometry) {
        if (!this.enabled) {
            return null;
        }
        return this.cache.computeIfAbsent(geometry.source(), source -> CachedMeshBuffers.prebuild(geometry));
    }

    @Nullable
    public CachedMeshBuffers get(ResourceLocation source) {
        return this.cache.get(source);
    }

    /**
     * 强制重新装箱某个网格（用于 GL 对象被外部销毁 / 上下文丢失后重建）。
     * 旧条目会被立即释放，因此只能在渲染线程调用。
     */
    @Nullable
    public CachedMeshBuffers put(ObjGeometry geometry) {
        if (!this.enabled) {
            return null;
        }
        CachedMeshBuffers fresh = CachedMeshBuffers.prebuild(geometry);
        releaseOne(this.cache.put(geometry.source(), fresh));
        return fresh;
    }

    /**
     * 资源重载的 apply 阶段：整批换成新一代条目，并释放上一代的 VBO。
     * 必须在渲染线程调用。
     */
    public void replaceAll(Map<ResourceLocation, CachedMeshBuffers> staged) {
        List<CachedMeshBuffers> stale = new ArrayList<>(this.cache.values());
        this.cache.clear();
        this.cache.putAll(staged);
        for (CachedMeshBuffers buffers : stale) {
            buffers.release();
        }
    }

    /**
     * 渲染线程：把缓存里所有待上传条目变成真正的 VBO。
     * 由重载监听器的 apply 阶段调用，因此首帧之后就不会再有装箱→上传的等待。
     */
    public void uploadStaged() {
        if (!this.enabled) {
            return;
        }
        for (CachedMeshBuffers buffers : this.cache.values()) {
            if (buffers.needsUpload()) {
                buffers.upload();
            }
        }
    }

    /** 单个网格的惰性上传（懒加载路径首次访问时），不在渲染线程就退回 CPU 提交。 */
    public void uploadNow(CachedMeshBuffers buffers) {
        if (this.enabled && buffers.needsUpload() && RenderSystem.isOnRenderThread()) {
            buffers.upload();
        }
    }

    /** 丢弃某个网格的显存（解析结果保留，下次访问重新上传）。 */
    public void discard(ResourceLocation source) {
        releaseOne(this.cache.remove(source));
    }

    /** 释放全部 VBO；GL 上下文丢失或资源重载时使用。 */
    public void clear() {
        if (this.cache.isEmpty()) {
            return;
        }
        List<CachedMeshBuffers> stale = new ArrayList<>(this.cache.values());
        this.cache.clear();
        if (RenderSystem.isOnRenderThreadOrInit()) {
            for (CachedMeshBuffers buffers : stale) {
                buffers.release();
            }
        } else {
            RenderSystem.recordRenderCall(() -> stale.forEach(CachedMeshBuffers::release));
        }
    }

    /** 遍历当前驻留条目（只读快照），供调试面板统计。 */
    public Collection<CachedMeshBuffers> cached() {
        return List.copyOf(this.cache.values());
    }

    public int size() {
        return this.cache.size();
    }

    public long uploadedTriangles() {
        long sum = 0L;
        for (CachedMeshBuffers buffers : this.cache.values()) {
            if (buffers.ready()) {
                sum += buffers.triangles();
            }
        }
        return sum;
    }

    public long uploadedBytes() {
        long sum = 0L;
        for (CachedMeshBuffers buffers : this.cache.values()) {
            if (buffers.ready()) {
                sum += buffers.bytes();
            }
        }
        return sum;
    }

    private void releaseOne(@Nullable CachedMeshBuffers buffers) {
        if (buffers == null) {
            return;
        }
        if (RenderSystem.isOnRenderThreadOrInit()) {
            buffers.release();
        } else {
            RenderSystem.recordRenderCall(buffers::release);
        }
    }
}
