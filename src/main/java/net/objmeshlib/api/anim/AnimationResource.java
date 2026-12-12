package net.objmeshlib.api.anim;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 一份动画 JSON 资源解析后的结果：骨架 + 全部命名动画。
 *
 * <p>该对象不可变、可被多个渲染实例共享；每帧可变的姿态在 {@link AnimationPlayer} 里，
 * 每个实例 {@code new AnimationPlayer(resource)}（或 {@link AnimationPlayer#of(AnimationResource)}）。
 */
public final class AnimationResource {
    private final net.minecraft.resources.ResourceLocation source;
    private final Skeleton skeleton;
    private final Map<String, AnimationClip> clips;

    public AnimationResource(
            net.minecraft.resources.ResourceLocation source,
            Skeleton skeleton,
            Map<String, AnimationClip> clips
    ) {
        this.source = source;
        this.skeleton = skeleton;
        // 不用 Map.copyOf：它会打乱 JSON 里的声明顺序，调试 UI 列举动画时希望保持稳定顺序
        this.clips = Collections.unmodifiableMap(new LinkedHashMap<>(clips));
    }

    /** 来源 JSON 的 ResourceLocation。 */
    public net.minecraft.resources.ResourceLocation source() {
        return this.source;
    }

    public Skeleton skeleton() {
        return this.skeleton;
    }

    public Map<String, AnimationClip> clips() {
        return this.clips;
    }

    public AnimationClip clip(String name) {
        return this.clips.get(name);
    }

    public Set<String> clipNames() {
        return this.clips.keySet();
    }

    /** 没有任何动画时（只声明了骨架）返回一个只保持绑定姿态的播放器。 */
    public AnimationPlayer createPlayer() {
        return new AnimationPlayer(this);
    }

    /** 便捷方法：把全部动画按声明顺序导出，供外部调试 UI 列举。 */
    public Collection<AnimationClip> clipsOrdered() {
        return this.clips.values();
    }

    @Override
    public String toString() {
        return "AnimationResource{" + this.source + ", bones=" + this.skeleton.boneCount() + ", clips=" + this.clips.keySet() + '}';
    }
}
