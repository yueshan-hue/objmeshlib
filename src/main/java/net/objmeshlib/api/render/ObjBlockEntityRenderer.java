package net.objmeshlib.api.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.objmeshlib.api.ObjInstance;
import net.objmeshlib.api.block.ObjBlockMeshChoice;
import net.objmeshlib.api.block.ObjBlockMeshDeclaration;
import net.objmeshlib.api.block.ObjBlockMeshes;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 库侧统一方块实体渲染器：按 {@link ObjBlockMeshes} 声明解析网格并绘制。
 *
 * <h2>使用方</h2>
 * <pre>{@code
 * ObjBlockMeshes.bind(MY_BE.get(), ResourceLocation.fromNamespaceAndPath("mymod", "machine"));
 * event.registerBlockEntityRenderer(MY_BE.get(), ObjBlockEntityRenderer::new);
 * // 方块需 RenderShape.INVISIBLE，否则原版模型会与库网格叠画
 * }</pre>
 *
 * <h2>位置缓存</h2>
 * 实例按 {@link BlockPos} 缓存，在<strong>首次渲染</strong>时创建——不只靠放置事件。
 * 否则「只监听 BlockEntityPlaceEvent 置 dirty」会导致新放方块永不出现
 * （见路线图既有坑）。卸载/移除后靠周期性清理和坐标校验回收。
 */
@OnlyIn(Dist.CLIENT)
public class ObjBlockEntityRenderer<T extends BlockEntity> implements BlockEntityRenderer<T> {
    private static final long CACHE_STALE_TICKS = 200L;

    private record Held(
            ObjInstance inst,
            ResourceLocation mesh,
            @Nullable ResourceLocation animation,
            @Nullable String clip,
            double[] lastNow,
            long lastSeenGameTime
    ) {}

    private final Map<Long, Held> byPos = new ConcurrentHashMap<>();

    public ObjBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(T be, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        ObjBlockMeshDeclaration decl = ObjBlockMeshes.declarationFor(be.getType());
        if (decl == null) {
            return;
        }
        BlockState state = be.getBlockState();
        ObjBlockMeshChoice choice = decl.resolve(state);
        if (choice == null) {
            return;
        }
        BlockPos pos = be.getBlockPos();
        long key = pos.asLong();
        long gameTime = be.getLevel() == null ? 0L : be.getLevel().getGameTime();
        Held held = byPos.get(key);
        if (held == null
                || !held.mesh.equals(choice.mesh())
                || !java.util.Objects.equals(held.animation, choice.animation())) {
            ObjInstance inst = ObjInstance.of(choice.mesh(), choice.animation());
            held = new Held(inst, choice.mesh(), choice.animation(), choice.clip(),
                    new double[]{Double.NaN}, gameTime);
            byPos.put(key, held);
        } else {
            held = new Held(held.inst, held.mesh, held.animation, choice.clip(),
                    held.lastNow, gameTime);
            byPos.put(key, held);
        }

        ObjInstance inst = held.inst;
        if (!inst.hasGeometry()) {
            return;
        }

        double now = gameTime + partialTick;
        double last = held.lastNow[0];
        held.lastNow[0] = now;
        if (inst.hasAnimation()) {
            String want = choice.clip();
            if (want != null && (inst.currentClip() == null || !want.equals(inst.currentClip()))) {
                inst.play(want);
            }
            float delta = (float) Math.min(Math.max((now - (Double.isNaN(last) ? now : last)) / 20.0D, 0.0D), 0.25D);
            inst.update(delta);
        }

        poseStack.pushPose();
        if (choice.rotX() != 0) {
            poseStack.translate(0.5D, 0.5D, 0.5D);
            poseStack.mulPose(Axis.XP.rotationDegrees(choice.rotX()));
            poseStack.translate(-0.5D, -0.5D, -0.5D);
        }
        if (choice.rotY() != 0) {
            poseStack.translate(0.5D, 0.5D, 0.5D);
            poseStack.mulPose(Axis.YP.rotationDegrees(choice.rotY()));
            poseStack.translate(-0.5D, -0.5D, -0.5D);
        }
        Vector3f center = inst.bounds().center();
        poseStack.translate(0.5D - center.x, 0.5D - center.y, 0.5D - center.z);
        inst.setInterpolation(partialTick);
        inst.render(poseStack, bufferSource, ObjMeshRenderer.FULL_BRIGHT_LIGHT, packedOverlay);
        poseStack.popPose();

        if ((gameTime & 31L) == 0L) {
            prune(gameTime);
        }
    }

    private void prune(long gameTime) {
        Iterator<Map.Entry<Long, Held>> it = byPos.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Held> e = it.next();
            if (gameTime - e.getValue().lastSeenGameTime > CACHE_STALE_TICKS) {
                it.remove();
            }
        }
    }

    /** 测试 / 调试：当前缓存条目数。 */
    public int cachedCount() {
        return this.byPos.size();
    }
}
