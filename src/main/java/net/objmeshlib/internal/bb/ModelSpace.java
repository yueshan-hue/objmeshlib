package net.objmeshlib.internal.bb;

import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.anim.AnimationClip;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.BoneTrack;
import net.objmeshlib.api.anim.Skeleton;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 把文件坐标换算到 {@link net.objmeshlib.internal.bb.BbModelParser#build} 烘焙后的顶点空间。
 *
 * <p>顶点：{@code p' = p * scale + offset}，若 {@code convertToMinecraftSpace} 再把 z 取反。
 * 骨架 pivot 是绝对点，必须走同一变换；动画 position 是相对绑定的位移，只乘 scale 并在镜像时翻 z，不加 offset。
 */
@ApiStatus.Internal
public final class ModelSpace {
    private static final Map<Skeleton, Space> SPACES = Collections.synchronizedMap(new WeakHashMap<>());

    private ModelSpace() {}

    public record Space(float scale, boolean mirrorZ, float offsetX, float offsetY, float offsetZ) {
        public static Space of(ObjParseOptions options) {
            Vector3f offset = options.offset();
            return new Space(options.scale(), options.convertToMinecraftSpace(), offset.x, offset.y, offset.z);
        }

        public Vector3f point(float x, float y, float z) {
            float px = x * this.scale + this.offsetX;
            float py = y * this.scale + this.offsetY;
            float pz = z * this.scale + this.offsetZ;
            return new Vector3f(px, py, this.mirrorZ ? -pz : pz);
        }

        public Vector3f delta(Vector3f v) {
            float pz = v.z * this.scale;
            return new Vector3f(v.x * this.scale, v.y * this.scale, this.mirrorZ ? -pz : pz);
        }

        public boolean identityDelta() {
            return this.scale == 1.0F && !this.mirrorZ;
        }
    }

    /** 自定义动画 JSON 自带骨架的资源：关键帧与骨骼 translate 仍是文件单位，绑定到模型时再换算。 */
    private static final Map<AnimationResource, Boolean> FILE_UNIT_CUSTOM =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final Map<AnimationResource, Map<Space, AnimationResource>> ADAPTED =
            Collections.synchronizedMap(new WeakHashMap<>());

    public static void markFileUnitCustom(AnimationResource resource) {
        if (resource != null) {
            FILE_UNIT_CUSTOM.put(resource, Boolean.TRUE);
        }
    }

    public static boolean isFileUnitCustom(AnimationResource resource) {
        return resource != null && FILE_UNIT_CUSTOM.containsKey(resource);
    }

    /**
     * 把自带骨架的自定义动画 JSON 换算到目标模型的烘焙空间。
     * 仅当资源是自定义 JSON、它自己的骨架没有记录空间、且目标模型骨架记录了非恒等空间时才换算；
     * 返回副本，原资源不动（同一份 JSON 可能同时给 OBJ 与缩放模型用）。
     */
    public static AnimationResource adaptCustom(AnimationResource resource, @Nullable Skeleton modelSkeleton) {
        if (resource == null || !isFileUnitCustom(resource)) {
            return resource;
        }
        if (recalled(resource.skeleton()) != null) {
            return resource;
        }
        Space space = recalled(modelSkeleton);
        if (space == null || space.identityDelta()) {
            return resource;
        }
        synchronized (ADAPTED) {
            Map<Space, AnimationResource> bySpace = ADAPTED.computeIfAbsent(resource, k -> new HashMap<>());
            AnimationResource cached = bySpace.get(space);
            if (cached != null) {
                return cached;
            }
            AnimationResource converted = convertCustom(resource, space, modelSkeleton);
            bySpace.put(space, converted);
            return converted;
        }
    }

    private static AnimationResource convertCustom(AnimationResource resource, Space space, @Nullable Skeleton modelSkeleton) {
        Skeleton src = resource.skeleton();
        Skeleton.Builder builder = Skeleton.builder();
        for (int i = 0; i < src.boneCount(); i++) {
            int parent = src.parent(i);
            String parentName = parent < 0 ? null : src.boneName(parent);
            Vector3f translate = space.delta(new Vector3f(src.bindTranslation(i)));
            Vector3f pivot = src.bindPivot(i) == null ? null : space.point(
                    src.bindPivot(i).x, src.bindPivot(i).y, src.bindPivot(i).z);
            // 自定义 JSON 的骨架没有锚点；借用目标模型同名骨骼已换算好的锚点，
            // 否则旋转会绕原点，部件离开关节（原版 json 的元素中心、geo 的 pivot）。
            if (pivot == null && modelSkeleton != null) {
                int mi = modelSkeleton.boneIndex(src.boneName(i));
                if (mi >= 0 && modelSkeleton.bindPivot(mi) != null) {
                    pivot = new Vector3f(modelSkeleton.bindPivot(mi));
                }
            }
            Quaternionf rotation = new Quaternionf(src.bindRotation(i));
            if (space.mirrorZ()) {
                rotation = mirrorRotation(rotation);
            }
            builder.boneQuat(src.boneName(i), parentName, translate, rotation,
                    new Vector3f(src.bindScale(i)), pivot);
        }
        Skeleton skeleton = builder.build();
        Map<String, AnimationClip> clips = new LinkedHashMap<>();
        for (Map.Entry<String, AnimationClip> entry : resource.clips().entrySet()) {
            clips.put(entry.getKey(), convertClip(entry.getValue(), space));
        }
        return new AnimationResource(resource.source(), skeleton, clips);
    }

    private static AnimationClip convertClip(AnimationClip clip, Space space) {
        List<BoneTrack> tracks = new ArrayList<>(clip.tracks().size());
        for (BoneTrack track : clip.tracks()) {
            tracks.add(convertTrack(track, space));
        }
        return new AnimationClip(clip.name(), clip.durationSeconds(), clip.loop(), clip.speed(), tracks, clip.events());
    }

    public static BoneTrack convertTrack(BoneTrack track, Space space) {
        BoneTrack.VectorKey[] position = track.positionKeys();
        BoneTrack.VectorKey[] scaled = new BoneTrack.VectorKey[position.length];
        for (int i = 0; i < position.length; i++) {
            BoneTrack.VectorKey key = position[i];
            scaled[i] = new BoneTrack.VectorKey(key.time(), space.delta(new Vector3f(key.value())), key.interpolation());
        }
        BoneTrack.RotationKey[] rotation = track.rotationKeys();
        if (space.mirrorZ()) {
            BoneTrack.RotationKey[] mirrored = new BoneTrack.RotationKey[rotation.length];
            for (int i = 0; i < rotation.length; i++) {
                BoneTrack.RotationKey key = rotation[i];
                Vector3f euler = key.eulerDegrees() == null ? null
                        : new Vector3f(-key.eulerDegrees().x, -key.eulerDegrees().y, key.eulerDegrees().z);
                mirrored[i] = new BoneTrack.RotationKey(key.time(), mirrorRotation(key.value()), key.interpolation(), euler);
            }
            rotation = mirrored;
        }
        return new BoneTrack(track.boneName(), scaled, rotation, track.scaleKeys(), track.visibilityKeys(), track.rotationOrder());
    }

    public static void remember(Skeleton skeleton, ObjParseOptions options) {
        if (skeleton != null && options != null) {
            SPACES.put(skeleton, Space.of(options));
        }
    }

    @Nullable
    public static Space recalled(Skeleton skeleton) {
        return skeleton == null ? null : SPACES.get(skeleton);
    }

    /** Z 镜像共轭：欧拉 x/y 取反，z 不变。 */
    public static Quaternionf mirrorRotation(Quaternionf q) {
        return new Quaternionf(-q.x, -q.y, q.z, q.w);
    }
}
