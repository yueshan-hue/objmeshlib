package net.objmeshlib.internal.load;

import net.objmeshlib.api.load.IModelParser;
import net.objmeshlib.internal.bb.BbTextureStore;
import org.jetbrains.annotations.ApiStatus;

import java.util.List;

/**
 * 库内置解析器的组装点（内部实现）。
 *
 * <p>返回顺序不重要，管理器按 {@link IModelParser#priority()} 降序分派。
 * 新增一种格式 = 新增一个 {@code *FormatParser} 类 + 在这里加一行，或者干脆由
 * 使用方自己 {@code registerParser} —— 核心管线不需要改动。
 */
@ApiStatus.Internal
public final class BuiltinModelParsers {
    private BuiltinModelParsers() {
    }

    /**
     * @param textures 内嵌贴图登记表（bbmodel 通路需要）；每个管理器实例持有一份
     */
    public static List<IModelParser> create(BbTextureStore textures) {
        return List.of(
                new BbProjectFormatParser(textures),
                new GeoFormatParser(),
                new ObjFormatParser(),
                new VanillaJsonFormatParser()
        );
    }
}
