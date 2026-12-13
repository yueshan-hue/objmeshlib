package net.objmeshlib.internal.client.attach;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.objmeshlib.api.attach.AttachRule;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 「试穿 / 试拿」按钮背后的那点小动作（内部实现，只在开发期被调用）。
 *
 * <h2>为什么必须这么做</h2>
 * 挂点位置对不对，只有让模型真的画在玩家身上才看得出来。原版决定画不画护甲的唯一依据是
 * {@code entity.getItemBySlot(slot)}，所以编辑器要么让用户自己去背包穿（每改一次数值都要
 * 开关背包，根本没法逐帧比对），要么替他把东西穿上。这里选后者。
 *
 * <h2>怎么保证不弄丢东西</h2>
 * 做法是「合成一份穿上，原件复制进 {@link #STASH}，关闭时逐槽塞回去」，全程<b>不动</b>背包里的
 * 任何一格。因此：
 * <ul>
 *     <li>不会重复生成物品（穿上的是 {@code item.getDefaultInstance()}，本来就不存在）；</li>
 *     <li>归还的是原件的完整副本，NBT、耐久、附魔都保留；</li>
 *     <li>唯一的失败窗口是「穿着试穿件时游戏崩溃」——那件合成品会留在槽里，而原件的副本随之丢失，
 *         所以这条路只挂在 {@code FMLEnvironment.production == false} 的工具上，正式使用方
 *         永远碰不到。</li>
 * </ul>
 */
@OnlyIn(Dist.CLIENT)
public final class AttachTryOn {
    /** 装备槽 → 被换下来的原件副本。保持插入序，脱下的时候按原路退回。 */
    private static final Map<EquipmentSlot, ItemStack> STASH = new LinkedHashMap<>();

    private AttachTryOn() {
    }

    public static boolean hasStash() {
        return !STASH.isEmpty();
    }

    /** 给面板底部显示的「已暂存 n 件」。 */
    public static String status() {
        return STASH.isEmpty() ? "" : "（已试穿 " + STASH.size() + " 件，关闭界面自动脱下）";
    }

    /** 按规则试穿（护甲槽）或试拿（主手）。 */
    public static String wear(AttachRule rule) {
        LocalPlayer player = player();
        if (player == null) {
            return "!玩家还没就绪";
        }
        Item item = resolveItem(rule);
        if (item == null) {
            return rule.kind() == AttachRule.Kind.ARMOR
                    ? "!这条规则没点名可生成的物品（只写了标签），先在 items 里补一件再试穿"
                    : "!这条规则没点名物品，手持通路要有 builtin/entity 模型的自定义物品才能试拿";
        }
        EquipmentSlot slot = targetSlot(rule, item);
        if (slot == EquipmentSlot.BODY) {
            slot = EquipmentSlot.CHEST;   // 马铠那类，人形不走这条路
        }
        ItemStack worn = player.getItemBySlot(slot);
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        if (worn.is(item)) {
            return "已经穿着/拿着 " + id + "，无需试穿";
        }
        if (!STASH.containsKey(slot) && !worn.isEmpty()) {
            STASH.put(slot, worn.copy());
        }
        ItemStack tryOn = item.getDefaultInstance();
        tryOn.setCount(1);
        player.setItemSlot(slot, tryOn);
        return "已试穿 " + id + " → " + slot.getName() + AttachTryOn.status();
    }

    /** 逐槽退回原件；没穿过也安全（空操作）。 */
    public static String take() {
        if (STASH.isEmpty()) {
            return "没有试穿件可脱";
        }
        LocalPlayer player = player();
        if (player == null) {
            return "!玩家已离场，试穿件先留在原位（下次进入世界再执行 /objattach take）";
        }
        for (Map.Entry<EquipmentSlot, ItemStack> entry : STASH.entrySet()) {
            player.setItemSlot(entry.getKey(), entry.getValue());
        }
        int n = STASH.size();
        STASH.clear();
        return "已脱下 " + n + " 件试穿件并恢复原装备";
    }

    /** 面板上「这件本来穿在哪个槽」的提示，不改动任何东西。 */
    @Nullable
    public static EquipmentSlot slotFor(AttachRule rule) {
        Item item = resolveItem(rule);
        return rule.slot() != null ? rule.slot() : (item == null ? null : vanillaSlot(item));
    }

    private static EquipmentSlot targetSlot(AttachRule rule, Item item) {
        EquipmentSlot configured = rule.slot();
        if (configured != null) {
            return configured;
        }
        EquipmentSlot natural = vanillaSlot(item);
        return natural == null ? EquipmentSlot.MAINHAND : natural;
    }

    @Nullable
    private static EquipmentSlot vanillaSlot(Item item) {
        return item instanceof ArmorItem armor ? armor.getEquipmentSlot() : null;
    }

    /** 规则点名的第一件存在的物品；只有标签或 id 写错时返回 {@code null}。 */
    @Nullable
    private static Item resolveItem(AttachRule rule) {
        for (ResourceLocation id : rule.items()) {
            Item item = BuiltInRegistries.ITEM.get(id);
            if (item != null) {
                return item;
            }
        }
        return null;
    }

    @Nullable
    private static LocalPlayer player() {
        Minecraft mc = Minecraft.getInstance();
        return mc == null ? null : mc.player;
    }
}
