package net.objmeshlib.api.load;

import net.minecraft.resources.ResourceLocation;

/**
 * 内嵌 / 程序生成贴图的登记出口（解析线程可用，不触碰 GL）。
 *
 * <p>典型场景：{@code .bbmodel} 的 base64 内嵌 PNG 不在资源包里，原版纹理系统
 * 按路径加载不到；解析器把字节交进来换取一个合成 {@link ResourceLocation}，
 * 写进 {@code net.objmeshlib.api.mesh.ObjMaterial#colorTexture()}，
 * 库会在重载应用阶段（渲染线程）把它装载进原版 {@code TextureManager}，
 * 并在不再被任何网格引用时自动释放。
 */
public interface IModelTextures {
    /**
     * 登记一份 PNG 字节，返回可直接用于材质的贴图 id。
     *
     * @param modelSource   产生这份像素的模型 id，用于生成互不冲突的合成路径
     * @param suggestedName 可读名字（可空），仅影响合成路径的可读性
     * @param pngBytes      PNG 文件字节
     * @return 贴图 id；字节不合法（非 PNG / 空）时返回 {@code null}，调用方按无贴图处理
     */
    ResourceLocation put(ResourceLocation modelSource, String suggestedName, byte[] pngBytes);
}
