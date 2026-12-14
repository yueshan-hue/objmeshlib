package net.objmeshlib.internal.load;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.load.IModelContext;
import net.objmeshlib.api.load.IModelParser;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.internal.bb.GeoJsonParser;
import org.jetbrains.annotations.ApiStatus;

import java.io.BufferedReader;
import java.io.IOException;

/**
 * GeckoLib / Bedrock {@code .geo.json} 几何解析器（内部实现），包装 {@link GeoJsonParser}。
 *
 * <p>geo.json 不内嵌像素也没有贴图路径字段，资源包通路下材质走白图；
 * 需要精确贴图的使用方可以改用对应的 {@code .bbmodel} 源工程，
 * 或为同一个 id 注册 {@code net.objmeshlib.api.load.IModelProvider} 自行组装材质。
 */
@ApiStatus.Internal
public final class GeoFormatParser implements IModelParser {

    @Override
    public boolean supports(ResourceLocation id) {
        return id.getPath().endsWith(".geo.json");
    }

    @Override
    public ObjGeometry parse(ResourceLocation id, IModelContext ctx, ObjParseOptions options) {
        GeoJsonParser parser = new GeoJsonParser(null);
        try (BufferedReader reader = ParseSupport.open(ctx, id)) {
            return parser.parse(id, reader, options);
        } catch (IOException e) {
            throw new ObjParseException("geo.json 读取失败", id, e);
        }
    }

    @Override
    public ObjParseOptions defaults() {
        return ObjParseOptions.presetBlockbench();
    }

    @Override
    public int priority() {
        return 20;
    }
}
