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

    // —— GeckoLib / Bedrock 通路：骨架在 .geo.json，剪辑在配对的 .animation.json ——
    /** 真实导出件（BR_RP 的棺材）：骨骼含 lid，多帧数值关键帧，loop 写的是 hold_on_last_frame。 */
    public static final net.minecraft.resources.ResourceLocation COFFIN_MODEL =
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(AaaMod.MOD_ID, "models/entity/coffin.geo.json");
    public static final net.minecraft.resources.ResourceLocation COFFIN_ANIM =
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(AaaMod.MOD_ID, "animations/coffin.animation.json");
    /** 第二对只注册不摆放：关键帧乱序 + pre/post 把手 + catmullrom + 7200 秒时长，取证靠日志。 */
    public static final net.minecraft.resources.ResourceLocation CHEST_MODEL =
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(AaaMod.MOD_ID, "models/entity/chest_entity.geo.json");
    public static final net.minecraft.resources.ResourceLocation CHEST_ANIM =
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(AaaMod.MOD_ID, "animations/chest_entity.animation.json");
    /** coffin 方块默认播放的剪辑名（Bedrock 命名，两段式，不走短名映射）。 */
    static final String COFFIN_CLIP = "animation.coffin_open";

    private AaaClient() {
    }

    static void init(IEventBus modBus) {
        modBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> {
            event.registerBlockEntityRenderer(AaaMod.FOO_BE.get(), AaaBlockRenderer::new);
            // 实体桥 A/B：GeckoLib 一只、本桥 geo 一只、本桥 bbmodel 一只
            AaaAbTestRender.register(event);
        });
        if (Boolean.getBoolean("aaa.dev.shot")) {
            AaaDevProbe.register();
        }
        if (Boolean.getBoolean("aaa.dev.ab")) {
            AbTestProbe.register();
        }
    }

    /** 每个模型默认接哪条剪辑：bbmodel 用工程内嵌名，geo 用配对动画里的剪辑名。 */
    static String clipFor(net.minecraft.resources.ResourceLocation model) {
        return model == COFFIN_MODEL ? COFFIN_CLIP : ANIM_CLIP;
    }

    /**
     * 模型 → 配对的独立动画 id。GeckoLib 的剪辑不在网格文件里，必须建实例时显式绑定；
     * 返回 {@code null} 则回退到网格内嵌动画（bbmodel 通路）。
     */
    static net.minecraft.resources.ResourceLocation animFor(net.minecraft.resources.ResourceLocation model) {
        return model == COFFIN_MODEL ? COFFIN_ANIM : null;
    }

    /** 按所在方块选模型 id 的库渲染器；实例惰性取几何，重载后自动跟上新快照。 */
    static final class AaaBlockRenderer implements BlockEntityRenderer<BlockEntity> {
        /** 取证用：本渲染器被实际调用的次数（证明渲染通路跑起来了）。 */
        static final java.util.concurrent.atomic.AtomicLong RENDER_CALLS =
                new java.util.concurrent.atomic.AtomicLong();
        /** 取证用：最近一次渲染的动画实例（probe 诊断读它）。 */
        static volatile ObjInstance lastAnim;
        /** 取证用：最近一次渲染的 geo 动画实例。 */
        static volatile ObjInstance lastGeo;

        /** 实例 + 上帧「游戏刻+帧内比例」时间戳（动画 delta 的来源）。 */
        private record Held(ObjInstance inst, double[] lastNow) {
        }

        private final java.util.Map<net.minecraft.resources.ResourceLocation, Held> instances =
                new java.util.HashMap<>();

        AaaBlockRenderer(BlockEntityRendererProvider.Context context) {
        }

        private Held held(net.minecraft.resources.ResourceLocation model) {
            return instances.computeIfAbsent(model,
                    m -> new Held(ObjInstance.of(m, animFor(m)), new double[]{Double.NaN}));
        }

        @Override
        public void render(BlockEntity be, float partialTick, PoseStack poseStack,
                           MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
            RENDER_CALLS.incrementAndGet();
            net.minecraft.resources.ResourceLocation model =
                    be.getBlockState().is(AaaMod.FOO.get()) ? FOO_MODEL
                    : be.getBlockState().is(AaaMod.BAR.get()) ? BAR_MODEL
                    : be.getBlockState().is(AaaMod.COFFIN.get()) ? COFFIN_MODEL : ANIM_MODEL;
            Held held = held(model);
            ObjInstance inst = held.inst();
            if (!inst.hasGeometry()) {
                return; // missing / 未加载：静默降级，游戏不崩
            }
            // 动画推进：delta 取「游戏刻+帧内比例」的差分再除以 20 换算成秒（update 收秒）；静态模型 update() 无副作用
            double now = (be.getLevel() != null ? be.getLevel().getGameTime() : 0L) + partialTick;
            double last = held.lastNow()[0];
            held.lastNow()[0] = now;
            if (inst.hasAnimation()) {
                if (inst.currentClip() == null) {
                    inst.play(clipFor(model)); // 首帧自动接上该模型的默认剪辑
                }
                float delta = (float) Math.min(Math.max((now - (Double.isNaN(last) ? now : last)) / 20.0D, 0.0D), 0.25D);
                inst.update(delta);
                if (model == ANIM_MODEL) {
                    lastAnim = inst;
                } else if (model == COFFIN_MODEL) {
                    lastGeo = inst;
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
