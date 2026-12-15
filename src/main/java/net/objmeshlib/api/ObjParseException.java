package net.objmeshlib.api;

import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * OBJ / MTL / 动画 JSON 解析失败时抛出。
 *
 * <p>继承 {@link RuntimeException}：本库的解析大多发生在资源重载的异步线程或渲染懒加载路径上，
 * Checked 异常会把无谓的 {@code throws} 传染给使用方的接口。
 *
 * <p>但 {@code ObjMeshLib} 的「资源管理器」层不会让它冲出重载流程：
 * 单个文件解析失败会被记录进 {@link ObjMeshManager#failedMeshes()}，
 * 只影响该网格（返回 {@code null} 或兜底材质），其余资源照常加载。
 */
public class ObjParseException extends RuntimeException {
    @Nullable
    private final ResourceLocation source;

    public ObjParseException(String message) {
        super(message);
        this.source = null;
    }

    public ObjParseException(String message, @Nullable Throwable cause) {
        super(message, cause);
        this.source = null;
    }

    public ObjParseException(String message, @Nullable ResourceLocation source) {
        super(build(message, source));
        this.source = source;
    }

    public ObjParseException(String message, @Nullable ResourceLocation source, @Nullable Throwable cause) {
        super(build(message, source), cause);
        this.source = source;
    }

    /** 出错的文件；由内部解析器在已知来源时填入。 */
    @Nullable
    public ResourceLocation source() {
        return this.source;
    }

    private static String build(String message, @Nullable ResourceLocation source) {
        return source == null ? message : message + " [" + source + ']';
    }
}
