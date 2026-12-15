package net.objmeshlib.internal.anim;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.Skeleton;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.List;

/**
 * 一种动画文件格式的认领与加载入口（内部实现）。
 *
 * <p>与模型侧的 {@code api.load.IModelParser} 同构：管理器不判后缀，
 * 按链表顺序取第一个 {@link #supports} 命中的格式去加载。区别在于动画产物必须
 * 自带骨架，而 GeckoLib 的骨架在几何文件里，所以加载环境
 * {@link Source} 除了资源读取，还要能提供「配对几何的骨架」。
 *
 * <p>本接口不对使用方开放：新增动画格式目前仍需改库（放到 {@link #builtIn()} 末尾），
 * 等真有外部格式需求再提公开 SPI，避免过早固化契约。
 */
@ApiStatus.Internal
public interface AnimationFormat {
    /** 本格式是否负责该 id；只依据 id 本身（通常是后缀）判断，不读文件内容。 */
    boolean supports(ResourceLocation id);

    /**
     * 加载动画。
     *
     * @return 解析结果；文件不存在返回 {@code null}（由管理器记入失败集合）
     * @throws IOException 读取失败；格式层面的错误请抛 {@code ObjParseException}
     */
    @Nullable
    AnimationResource load(ResourceLocation id, Source source) throws IOException;

    /** 内置格式链，按分派顺序：GeckoLib 专用后缀在前，本库自定义格式兜底。 */
    static List<AnimationFormat> builtIn() {
        return List.of(new GeoAnimationFormat(), new CustomAnimationFormat());
    }

    /** 加载环境：资源读取 + 配对几何提供的骨架。 */
    interface Source {
        ResourceManager resources();

        /**
         * 该动画配对几何里的骨架。
         *
         * @return 未配对、几何解析失败或几何没有 {@code bones[]} 时返回 {@code null}
         */
        @Nullable
        Skeleton partnerSkeleton(ResourceLocation animationId);
    }
}
