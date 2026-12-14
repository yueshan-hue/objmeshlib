package net.aaa.testmod;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.objmeshlib.api.ObjInstance;
import net.objmeshlib.api.render.ObjMeshRenderer;

/**
 * 客户端装配（仅逻辑客户端类加载）：定义模型 id、挂 BEV 渲染器。
 * 全程只用 {@code net.objmeshlib.api}。
 */
@OnlyIn(Dist.CLIENT)
public final class AaaClient {
    /** OBJ 模型 id（就是资源包里的文件位置，库用 IModelParser 链按扩展名分派）。 */
    public static final net.minecraft.resources.ResourceLocation FOO_MODEL =
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(AaaMod.MOD_ID, "models/block/foo.obj");
    /** 原版 JSON（elements 语法）模型 id。 */
    public static final net.minecraft.resources.ResourceLocation BAR_MODEL =
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(AaaMod.MOD_ID, "models/block/bar.json");
    /** bbmodel（内嵌骨骼动画）模型 id；贴图全部内嵌 base64，无外置依赖。 */
    public static final net.minecraft.resources.ResourceLocation ANIM_MODEL =
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(AaaMod.MOD_ID, "models/block/anim.bbmodel");
    /** anim 方块默认播放的内嵌剪辑名（即 Blockbench 工程的 animations[].name）。 */
    static final String ANIM_CLIP = "animation.medical_stabilization_chamber.working";

    private AaaClient() {
    }

    static void init(IEventBus modBus) {
        modBus.addListener((EntityRenderersEvent.RegisterRenderers event) ->
                event.registerBlockEntityRenderer(AaaMod.FOO_BE.get(), AaaBlockRenderer::new));
        if (Boolean.getBoolean("aaa.dev.shot")) {
            AaaDevProbe.register();
        }
    }

    /** 按所在方块选模型 id 的库渲染器；实例惰性取几何，重载后自动跟上新快照。 */
    static final class AaaBlockRenderer implements BlockEntityRenderer<BlockEntity> {
        /** 取证用：本渲染器被实际调用的次数（证明渲染通路跑起来了）。 */
        static final java.util.concurrent.atomic.AtomicLong RENDER_CALLS =
                new java.util.concurrent.atomic.AtomicLong();
        /** 取证用：最近一次渲染的动画实例（probe 诊断读它）。 */
        static volatile ObjInstance lastAnim;

        /** 实例 + 上帧「游戏刻+帧内比例」时间戳（动画 delta 的来源）。 */
        private record Held(ObjInstance inst, double[] lastNow) {
        }

        private final java.util.Map<net.minecraft.resources.ResourceLocation, Held> instances =
                new java.util.HashMap<>();

        AaaBlockRenderer(BlockEntityRendererProvider.Context context) {
        }

        private Held held(net.minecraft.resources.ResourceLocation model) {
            return instances.computeIfAbsent(model, m -> new Held(ObjInstance.of(m), new double[]{Double.NaN}));
        }

        @Override
        public void render(BlockEntity be, float partialTick, PoseStack poseStack,
                           MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
            RENDER_CALLS.incrementAndGet();
            net.minecraft.resources.ResourceLocation model =
                    be.getBlockState().is(AaaMod.FOO.get()) ? FOO_MODEL
                    : be.getBlockState().is(AaaMod.BAR.get()) ? BAR_MODEL : ANIM_MODEL;
            Held held = held(model);
            ObjInstance inst = held.inst();
            if (!inst.hasGeometry()) {
                return; // missing / 未加载：静默降级，游戏不崩
            }
            // 动画推进：delta 取「游戏刻+帧内比例」的差分；静态模型 update() 无副作用
            double now = (be.getLevel() != null ? be.getLevel().getGameTime() : 0L) + partialTick;
            double last = held.lastNow()[0];
            held.lastNow()[0] = now;
            if (inst.hasAnimation()) {
                if (inst.currentClip() == null) {
                    inst.play(ANIM_CLIP); // 首帧自动接上 bbmodel 内嵌剪辑
                }
                float delta = (float) Math.min(Math.max(now - (Double.isNaN(last) ? now : last), 0.0D), 0.25D);
                inst.update(delta);
                if (model == ANIM_MODEL) {
                    lastAnim = inst;
                }
            }
            poseStack.pushPose();
            // 不写死尺寸：拿 bounds() 把包围盒中心对齐到方块中心，模型自带尺寸直接保留
            org.joml.Vector3f center = inst.bounds().center();
            poseStack.translate(0.5D - center.x, 0.5D - center.y, 0.5D - center.z);
            inst.setInterpolation(partialTick);
            inst.render(poseStack, bufferSource, ObjMeshRenderer.FULL_BRIGHT_LIGHT, packedOverlay);
            poseStack.popPose();
        }
    }
}
