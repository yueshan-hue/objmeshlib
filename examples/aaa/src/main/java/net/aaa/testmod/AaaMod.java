package net.aaa.testmod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.objmeshlib.api.ObjMeshLib;

/**
 * 验收 mod（命名空间 aaa）：以纯外部使用方身份接入 ObjMeshLib，
 * 全程只 import {@code net.objmeshlib.api} 公共面。
 *
 * <ul>
 *     <li>{@code aaa:block/foo} —— OBJ 模型（注册 id {@code aaa:models/block/foo.obj}），验收 A；</li>
 *     <li>{@code aaa:block/bar} —— 原版 JSON 模型（注册 id {@code aaa:models/block/bar.json}），验收 B；</li>
 *     <li>{@code aaa:block/anim} —— bbmodel 模型（注册 id {@code aaa:models/block/anim.bbmodel}），
 *         内嵌骨骼动画随网格加载，由 {@code ObjInstance.play/update} 驱动，动画验收。</li>
 *     <li>{@code aaa:block/coffin} —— GeckoLib 通路（{@code .geo.json} 出骨架 +
 *         配对的 {@code .animation.json} 出剪辑），动画验收。</li>
 * </ul>
 *
 * <p>另有三只 {@code aaa:coffin_gl / coffin_obj / bb_obj}（见 {@link AaaAbTest}）同用一份
 * {@code coffin.geo.json}，分别交给 GeckoLib 与本桥的实体渲染器，做 1.4.0 §1.2 的左右对照。
 *
 * <p>四个方块都用 {@code RenderShape.INVISIBLE} + BlockEntity 渲染通路，
 * 把模型完全交给库解析与绘制；库不预注册任何东西，注册发生在本 mod 客户端初始化里。
 */
@Mod(AaaMod.MOD_ID)
public final class AaaMod {
    public static final String MOD_ID = "aaa";

    // —— 方块 / 方块实体 / 物品 / 标签页（通用侧）——
    public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(Registries.BLOCK, MOD_ID);
    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, MOD_ID);
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, MOD_ID);
    public static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MOD_ID);

    /** OBJ 通路方块：模型文件是 foo.obj + foo.mtl。 */
    public static final DeferredHolder<Block, Block> FOO = BLOCKS.register("foo",
            () -> new LibModelBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .noOcclusion()
                    .noLootTable()));

    /** 原版 JSON 通路方块：模型文件是 elements 语法的 bar.json。 */
    public static final DeferredHolder<Block, Block> BAR = BLOCKS.register("bar",
            () -> new LibModelBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.WOOD)
                    .noOcclusion()
                    .noLootTable()));

    /** bbmodel 通路方块：模型文件自带内嵌骨骼动画（Blockbench animations[]）。 */
    public static final DeferredHolder<Block, Block> ANIM = BLOCKS.register("anim",
            () -> new LibModelBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_CYAN)
                    .noOcclusion()
                    .noLootTable()));

    /** GeckoLib 通路方块：骨架来自 coffin.geo.json，剪辑来自配对的 coffin.animation.json。 */
    public static final DeferredHolder<Block, Block> COFFIN = BLOCKS.register("coffin",
            () -> new LibModelBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.PODZOL)
                    .noOcclusion()
                    .noLootTable()));

    public static final DeferredHolder<Item, BlockItem> FOO_ITEM = ITEMS.register("foo",
            () -> new BlockItem(FOO.get(), new Item.Properties()));
    public static final DeferredHolder<Item, BlockItem> BAR_ITEM = ITEMS.register("bar",
            () -> new BlockItem(BAR.get(), new Item.Properties()));
    public static final DeferredHolder<Item, BlockItem> ANIM_ITEM = ITEMS.register("anim",
            () -> new BlockItem(ANIM.get(), new Item.Properties()));
    public static final DeferredHolder<Item, BlockItem> COFFIN_ITEM = ITEMS.register("coffin",
            () -> new BlockItem(COFFIN.get(), new Item.Properties()));

    /** 四种方块共用一个 BE 类型；渲染时按所在方块挑模型 id。 */
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<AaaBlockEntity>> FOO_BE =
            BLOCK_ENTITIES.register("foo_bar",
                    () -> BlockEntityType.Builder.of(AaaBlockEntity::new,
                            FOO.get(), BAR.get(), ANIM.get(), COFFIN.get()).build(null));

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> TAB = TABS.register("tab",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.aaa"))
                    .icon(() -> new ItemStack(FOO_ITEM.get()))
                    .displayItems((params, output) -> {
                        output.accept(FOO_ITEM.get());
                        output.accept(BAR_ITEM.get());
                        output.accept(ANIM_ITEM.get());
                        output.accept(COFFIN_ITEM.get());
                    })
                    .build());

    /** 方块本体不交原版画，模型全交给库（RenderShape.INVISIBLE + BE 渲染通路）。 */
    static final class LibModelBlock extends Block implements net.minecraft.world.level.block.EntityBlock {
        LibModelBlock(Properties props) {
            super(props);
        }

        @Override
        public RenderShape getRenderShape(BlockState state) {
            return RenderShape.INVISIBLE;
        }

        /** 必须提供 BE，否则原版不会创建方块实体，库渲染器根本不会被调用。 */
        @Override
        public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
            return new AaaBlockEntity(pos, state);
        }
    }

    public AaaMod(IEventBus modBus, Dist dist) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        BLOCK_ENTITIES.register(modBus);
        TABS.register(modBus);
        // A/B 对照用的实体（1.4.0 §1.2 验收载体）：通用侧登记，服务端也要有
        AaaAbTest.registerCommon(modBus);

        if (dist == Dist.CLIENT) {
            // 验收 A/B 的核心调用：模型 id 由使用方决定，库按扩展名分派解析器。
            ObjMeshLib.register(AaaClient.FOO_MODEL);   // aaa:block/foo  -> .obj
            ObjMeshLib.register(AaaClient.BAR_MODEL);   // aaa:block/bar  -> 原版 .json
            ObjMeshLib.register(AaaClient.ANIM_MODEL);  // aaa:block/anim -> bbmodel（内嵌骨骼动画）
            // GeckoLib 通路：几何只出骨架，动画必须显式配对（库不按同名猜几何）
            ObjMeshLib.register(AaaClient.COFFIN_MODEL);
            ObjMeshLib.registerAnimation(AaaClient.COFFIN_ANIM, AaaClient.COFFIN_MODEL);
            ObjMeshLib.register(AaaClient.CHEST_MODEL);
            ObjMeshLib.registerAnimation(AaaClient.CHEST_ANIM, AaaClient.CHEST_MODEL);
            AaaClient.init(modBus);
        }
    }
}
