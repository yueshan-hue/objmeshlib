package com.example.consumermod;

import com.example.consumermod.client.ConsumerModClient;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * 消费方模组入口：演示「一个普通 NeoForge mod 如何把 ObjMeshLib 当前置库，
 * 注册一把用 .bbmodel 渲染的武器物品」。
 *
 * <p>本类只做<b>平台无关</b>的通用注册（物品 / 创造标签页）。所有与 ObjMeshLib、
 * 自定义物品渲染相关的东西都关在 {@code client} 包里，并且只在 {@link Dist#CLIENT} 下加载，
 * 这样服务端不会触碰任何客户端类。
 */
@Mod(ConsumerMod.MOD_ID)
public final class ConsumerMod {
    public static final String MOD_ID = "consumermod";

    // —— 物品注册表（通用侧）——
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);

    /**
     * 一把「热熔切割器」武器。这里用原版 {@link Item} 足矣——它只是一个静态展示模型；
     * 需要攻击/耐久等玩法时换成 SwordItem/SwordItem 的自定义子类即可，渲染链路与本例完全一致。
     */
    public static final DeferredItem<Item> SWORD =
            ITEMS.registerItem("sword", props -> new Item(props.stacksTo(1)));

    /**
     * 第二个演示物品：与 {@link #SWORD} 用的是同一份 {@code .bbmodel}，但客户端侧<b>一行 Java
     * 都不写</b>——渲染完全由 {@code config/objmeshlib_attachments.json} 驱动。两个物品放在一起
     * 就能对比「手写 IClientItemExtensions」与「数据驱动挂点表」两条通路是否画出同样的东西。
     *
     * <p>唯一的资源侧要求仍然不可避免：物品模型 JSON 得是 {@code "parent": "builtin/entity"}，
     * 否则原版根本不会走自定义渲染器。见 {@code assets/consumermod/models/item/cutter.json}。
     */
    public static final DeferredItem<Item> CUTTER =
            ITEMS.registerItem("cutter", props -> new Item(props.stacksTo(1)));

    // —— 创造标签页（方便进游戏直接拿到物品验证渲染）——
    public static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MOD_ID);

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> TEST_TAB = TABS.register("tab",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup." + MOD_ID))
                    .icon(() -> new ItemStack(SWORD.get()))
                    .displayItems((params, output) -> {
                        output.accept(SWORD.get());
                        output.accept(CUTTER.get());
                    })
                    .build());

    /**
     * @param modBus 本模组事件总线
     * @param dist   物理侧；服务端为 {@link Dist#DEDICATED_SERVER}
     */
    public ConsumerMod(IEventBus modBus, Dist dist) {
        // 通用注册：物品 + 标签页，服务端/客户端都要跑
        ITEMS.register(modBus);
        TABS.register(modBus);

        // 客户端专属：把物品接到 ObjMeshLib 的自定义渲染器上。
        // 刻意用显式 dist 分支而非 @EventBusSubscriber（后者 bus() 在 21.1 已标待删除）。
        if (dist == Dist.CLIENT) {
            ConsumerModClient.init(modBus);
        }
    }
}
