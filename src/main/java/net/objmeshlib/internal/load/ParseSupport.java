package net.objmeshlib.internal.load;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.load.IModelContext;
import org.jetbrains.annotations.ApiStatus;

import java.io.BufferedReader;
import java.io.IOException;

/**
 * 内置解析器的公共小工具（内部实现）。
 */
@ApiStatus.Internal
final class ParseSupport {
    private ParseSupport() {
    }

    /**
     * 以 {@link BufferedReader} 打开模型文件。缺失或 IO 错误统一包装成
     * {@link ObjParseException}，由管理器归入失败集合，绝不向上抛 Checked 异常。
     */
    static BufferedReader open(IModelContext ctx, ResourceLocation id) {
        Resource resource = openQuietly(ctx.resources(), id);
        if (resource == null) {
            throw new ObjParseException("资源包里找不到模型文件", id);
        }
        try {
            return resource.openAsReader();
        } catch (IOException e) {
            throw new ObjParseException("模型文件打不开", id, e);
        }
    }

    private static Resource openQuietly(ResourceManager manager, ResourceLocation id) {
        return manager.getResource(id).orElse(null);
    }
}
