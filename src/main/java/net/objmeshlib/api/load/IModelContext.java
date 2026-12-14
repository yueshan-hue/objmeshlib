package net.objmeshlib.api.load;

import net.minecraft.server.packs.resources.ResourceManager;
import net.objmeshlib.api.ObjParseException;

/**
 * 解析期提供给 {@link IModelParser} / {@link IModelProvider} 的运行环境。
 *
 * <p>实例由库的管理器构造，只在一次解析调用内有效。两个成员都是线程安全的：
 * 解析发生在原版资源重载的 worker 线程，禁止在这里创建 GL 对象或触碰纹理上传，
 * 贴图字节一律先经 {@link IModelTextures#put} 登记，由库在渲染线程统一装载。
 *
 * <p>约定：解析过程中遇到格式错误请抛 {@link ObjParseException}（运行时异常），
 * 不要抛 Checked 异常；库会捕获、记 warn 并把该 id 归入失败集合，绝不影响其他资源。
 */
public interface IModelContext {
    /** 当前一代的资源管理器（用于读模型引用的附属文件，如 {@code .mtl}）。 */
    ResourceManager resources();

    /** 内嵌 / 程序生成贴图的登记出口。 */
    IModelTextures textures();
}
