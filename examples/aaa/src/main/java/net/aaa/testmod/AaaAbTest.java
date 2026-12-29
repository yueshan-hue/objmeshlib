package net.aaa.testmod;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * A/B 对照的通用侧登记：三只同种怪 + 共用资源 id。
 *
 * <p>刻意与客户端渲染器（{@link AaaAbTestRender}）分文件：本文件在服务端也要加载，
 * 里外不能出现任何 {@code Dist.CLIENT} 类型；渲染器只在客户端事件里挂。
 */
public final class AaaAbTest {
    /**
     * 三方共用的资源 id。
     *
     * <p>{@link Assets#GL_GEO} 与 {@link Assets#OBJ_GEO} 指向<b>同一份 coffin 几何</b>的两个副本：
     * GeckoLib 只认 {@code assets/<ns>/geo/} 下的文件（{@code GeoModel#getBakedModel} 对不含
     * {@code geo/} 的路径直接抛异常），而本库沿用它既有的 {@code models/entity/} 位置。
     * 两份副本内容一字不差，正是「同一份 {@code .geo.json} 分别用两边渲染」。
     */
    public static final class Assets {
        public static final ResourceLocation GL_GEO =
                ResourceLocation.fromNamespaceAndPath(AaaMod.MOD_ID, "geo/entity/coffin.geo.json");
        public static final ResourceLocation OBJ_GEO =
                ResourceLocation.fromNamespaceAndPath(AaaMod.MOD_ID, "models/entity/coffin.geo.json");
        public static final ResourceLocation TEXTURE =
                ResourceLocation.fromNamespaceAndPath(AaaMod.MOD_ID, "textures/entity/misc/coffin.png");
        public static final ResourceLocation ANIMATION =
                ResourceLocation.fromNamespaceAndPath(AaaMod.MOD_ID, "animations/coffin.animation.json");
        /** 另一条通路的网格：Blockbench 工程，用来验 {@code ModelSpace} 能否 override 过去。 */
        public static final ResourceLocation BB_MESH =
                ResourceLocation.fromNamespaceAndPath(AaaMod.MOD_ID, "models/block/anim.bbmodel");

        private Assets() {
        }
    }

    /** 三只怪同一份实体类，只有渲染器不同：GL 一只、本桥 geo 一只、本桥 bbmodel 一只。 */
    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(Registries.ENTITY_TYPE, AaaMod.MOD_ID);

    public static final DeferredHolder<EntityType<?>, EntityType<AbTestMob>> COFFIN_GL =
            ENTITY_TYPES.register("coffin_gl", () -> abType("aaa_coffin_gl"));
    public static final DeferredHolder<EntityType<?>, EntityType<AbTestMob>> COFFIN_OBJ =
            ENTITY_TYPES.register("coffin_obj", () -> abType("aaa_coffin_obj"));
    public static final DeferredHolder<EntityType<?>, EntityType<AbTestMob>> BB_OBJ =
            ENTITY_TYPES.register("bb_obj", () -> abType("aaa_bb_obj"));

    private static EntityType<AbTestMob> abType(String key) {
        return EntityType.Builder.of(AbTestMob::new, MobCategory.CREATURE)
                .sized(1.6F, 1.8F)
                .clientTrackingRange(64)
                .build(key);
    }

    /** 通用侧登记（{@code AaaMod} 构造里无条件调用，属性三份共用同一个 supplier 实例）。 */
    public static void registerCommon(IEventBus modBus) {
        ENTITY_TYPES.register(modBus);
        modBus.addListener((EntityAttributeCreationEvent event) -> {
            AttributeSupplier attributes = AbTestMob.createAttributes().build();
            event.put(COFFIN_GL.get(), attributes);
            event.put(COFFIN_OBJ.get(), attributes);
            event.put(BB_OBJ.get(), attributes);
        });
    }

    private AaaAbTest() {
    }
}
