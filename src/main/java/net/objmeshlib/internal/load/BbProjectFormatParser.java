package net.objmeshlib.internal.load;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.load.IModelContext;
import net.objmeshlib.api.load.IModelParser;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.internal.bb.BbModelParser;
import net.objmeshlib.internal.bb.BbTextureStore;
import org.jetbrains.annotations.ApiStatus;

import java.io.BufferedReader;
import java.io.IOException;

/**
 * Blockbench 工程文件 {@code .bbmodel} 解析器（内部实现），包装 {@link BbModelParser}。
 *
 * <p>单位恒为 Blockbench 像素（16 = 1 格），且坐标系 / UV 已与 MC 同构，
 * 因此默认套 {@link ObjParseOptions#presetBlockbench()}；内嵌 base64 贴图经
 * {@link BbTextureStore} 合成 id，不走资源包路径。
 */
@ApiStatus.Internal
public final class BbProjectFormatParser implements IModelParser {
    private final BbTextureStore textures;

    public BbProjectFormatParser(BbTextureStore textures) {
        this.textures = textures;
    }

    @Override
    public boolean supports(ResourceLocation id) {
        return id.getPath().endsWith(".bbmodel");
    }

    @Override
    public ObjGeometry parse(ResourceLocation id, IModelContext ctx, ObjParseOptions options) {
        BbModelParser parser = new BbModelParser(textures);
        try (BufferedReader reader = ParseSupport.open(ctx, id)) {
            return parser.parse(id, reader, options);
        } catch (IOException e) {
            throw new ObjParseException("bbmodel 读取失败", id, e);
        }
    }

    @Override
    public ObjParseOptions defaults() {
        return ObjParseOptions.presetBlockbench();
    }

    @Override
    public int priority() {
        return 30;
    }
}
