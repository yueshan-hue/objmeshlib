package net.objmeshlib.internal;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjMeshManager;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.load.IModelParser;
import net.objmeshlib.api.load.IModelProvider;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 专用服务端使用的 no-op 管理器（内部实现，侧安全：不引用任何客户端类）。
 *
 * <p>渲染资源只在逻辑客户端有意义。若使用方在服务端误调
 * {@code ObjMeshLib#meshes()} 并访问内容，这里只记一条 warn，
 * 随后一律返回 missing / 空集合，绝不抛异常，也绝不加载客户端类。
 * 注意：{@code ObjMeshLib#register} 系列在服务端根本不会走到这里
 * （门面把注册记进自己的待发队列，不触碰管理器）。
 */
@ApiStatus.Internal
public final class ServerNoopMeshManager implements ObjMeshManager {
    public static final ServerNoopMeshManager INSTANCE = new ServerNoopMeshManager();

    private final AtomicBoolean warned = new AtomicBoolean();

    private ServerNoopMeshManager() {
    }

    private void warnOnce() {
        if (this.warned.compareAndSet(false, true)) {
            ObjLog.warn("服务端访问了网格管理器：渲染资源仅在逻辑客户端有效，本次及后续调用一律返回空结果");
        }
    }

    @Override
    public void register(ResourceLocation id) {
        warnOnce();
    }

    @Override
    public void register(ResourceLocation id, @Nullable ObjParseOptions options) {
        warnOnce();
    }

    @Override
    public void register(ResourceLocation id, IModelProvider provider) {
        warnOnce();
    }

    @Override
    public void registerAnimation(ResourceLocation animationJson) {
        warnOnce();
    }

    @Override
    public void putAnimation(ResourceLocation id, @Nullable AnimationResource resource) {
        warnOnce();
    }

    @Override
    public void registerParser(IModelParser parser) {
        warnOnce();
    }

    @Override
    public int discover(ResourceLocation directory) {
        warnOnce();
        return 0;
    }

    @Override
    public int discoverAnimations(ResourceLocation directory) {
        warnOnce();
        return 0;
    }

    @Override
    public Set<ResourceLocation> registeredMeshes() {
        return Set.of();
    }

    @Override
    public Set<ResourceLocation> registeredAnimations() {
        return Set.of();
    }

    @Override
    @Nullable
    public ObjGeometry geometry(ResourceLocation obj) {
        warnOnce();
        return null;
    }

    @Override
    public ObjGeometry geometryOrEmpty(ResourceLocation obj) {
        warnOnce();
        return ObjGeometry.missing(obj);
    }

    @Override
    @Nullable
    public AnimationResource animation(ResourceLocation animationJson) {
        warnOnce();
        return null;
    }

    @Override
    @Nullable
    public ObjParseOptions optionsOf(ResourceLocation obj) {
        return null;
    }

    @Override
    public Collection<ObjGeometry> loadedMeshes() {
        return List.of();
    }

    @Override
    public Collection<AnimationResource> loadedAnimations() {
        return List.of();
    }

    @Override
    public Set<ResourceLocation> failedMeshes() {
        return Set.of();
    }

    @Override
    public boolean isLoaded(ResourceLocation obj) {
        return false;
    }

    @Override
    public void setGpuCacheEnabled(boolean enabled) {
        warnOnce();
    }

    @Override
    public boolean isGpuCacheEnabled() {
        return false;
    }

    @Override
    public void invalidateAll() {
        // 服务端没有缓存，静默
    }

    @Override
    public void invalidateBuffers() {
        // 服务端没有 GL 对象，静默
    }

    @Override
    public int uploadedMeshCount() {
        return 0;
    }

    @Override
    public long uploadedTriangles() {
        return 0L;
    }

    @Override
    public long uploadedBytes() {
        return 0L;
    }
}
