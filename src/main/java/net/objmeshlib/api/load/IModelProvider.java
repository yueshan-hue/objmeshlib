package net.objmeshlib.api.load;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.mesh.ObjGeometry;

/**
 * 程序化模型提供者：不走任何文件格式，直接按 id 产出一份 {@link ObjGeometry}。
 *
 * <p>通过 {@code net.objmeshlib.api.ObjMeshLib#register(ResourceLocation, IModelProvider)}
 * 挂到某个 id 上。同一个 id 同时存在 {@link IModelParser} 分派与 provider 时，provider 优先。
 *
 * <h2>线程与容错</h2>
 * 与解析器相同：在 worker 线程调用、必须线程安全、禁止触碰 GL；
 * 失败请抛 {@link ObjParseException}，库会记 warn 并让该 id 走 missing model，
 * 不会让异常逃逸到重载流程之外。
 */
@FunctionalInterface
public interface IModelProvider {
    /**
     * 产出网格。返回 {@code null} 视为失败（等价于抛异常，库会归入失败集合并降级）。
     *
     * @param id  注册时使用的资源 id（也会成为 {@link ObjGeometry#source()} 的缓存键）
     * @param ctx 解析环境
     */
    ObjGeometry provide(ResourceLocation id, IModelContext ctx);
}
