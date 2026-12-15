package net.objmeshlib.internal.anim;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.anim.AnimationResource;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

/**
 * GeckoLib / Bedrock 的 {@code *.animation.json}（内部实现）。
 *
 * <p>这类文件只有关键帧、没有骨架，骨架由配对的 {@code .geo.json} 提供，
 * 因此注册时必须走带 {@code modelId} 的 {@code registerAnimation} 重载，否则
 * 拿不到骨架，本格式返回 {@code null}（记入失败集合并告警，不影响其他资源）。
 */
@ApiStatus.Internal
public final class GeoAnimationFormat implements AnimationFormat {
    /** GeckoLib 导出件固定用这个后缀；库不做「同名猜文件」的隐式推导。 */
    public static final String SUFFIX = ".animation.json";

    @Override
    public boolean supports(ResourceLocation id) {
        return id.getPath().endsWith(SUFFIX);
    }

    @Override
    @Nullable
    public AnimationResource load(ResourceLocation id, Source source) throws IOException {
        return new GeoAnimationLoader(source.resources()).load(id, source.partnerSkeleton(id));
    }
}
