package net.objmeshlib.internal.load;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.load.IModelContext;
import net.objmeshlib.api.load.IModelParser;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.internal.obj.ObjParser;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;

/**
 * OBJ + MTL 格式解析器（内部实现），包装 {@link ObjParser}。
 *
 * <p>OBJ 常见于 Blockbench 导出，默认带 Z 镜像与 V 翻转（{@link ObjParseOptions#DEFAULT}）。
 */
@ApiStatus.Internal
public final class ObjFormatParser implements IModelParser {

    @Override
    public boolean supports(ResourceLocation id) {
        return id.getPath().endsWith(".obj");
    }

    @Override
    public ObjGeometry parse(ResourceLocation id, IModelContext ctx, ObjParseOptions options) {
        // 与其他内置解析器保持同一条报错口径：文件缺失要说「找不到模型文件」，
        // 而不是笼统的「解析器返回 null」，方便调用方一眼看出是资源没打进包。
        if (ctx.resources().getResource(id).isEmpty()) {
            throw new ObjParseException("资源包里找不到模型文件", id);
        }
        try {
            return new ObjParser(ctx.resources()).parse(id, options);
        } catch (IOException e) {
            throw new ObjParseException("OBJ 读取失败", id, e);
        }
    }

    @Override
    public ObjParseOptions defaults() {
        return ObjParseOptions.DEFAULT;
    }

    @Override
    public int priority() {
        return 10;
    }
}
