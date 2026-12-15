package net.objmeshlib.internal.anim;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.anim.AnimationResource;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

/**
 * 本库自定义的动画 JSON（文件里自带 {@code skeleton}），链表的兜底项（内部实现）。
 *
 * <p>{@link #supports} 恒真，因此必须排在链尾；它不需要配对几何——骨架就在文件里。
 */
@ApiStatus.Internal
public final class CustomAnimationFormat implements AnimationFormat {

    @Override
    public boolean supports(ResourceLocation id) {
        return true;
    }

    @Override
    @Nullable
    public AnimationResource load(ResourceLocation id, Source source) throws IOException {
        return new AnimationJsonLoader(source.resources()).load(id);
    }
}
