package net.objmeshlib.internal.client.attach;

import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterial;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.attach.AttachColor;
import net.objmeshlib.api.attach.AttachRule;
import net.objmeshlib.api.render.ObjItemBlockEntityRenderer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.Map;

/**
 * 挂点通路的物品扩展（内部实现）。
 *
 * <h2>一个物品一个实例</h2>
 * {@link IClientItemExtensions#getCustomRenderer()} 不收物品参数，因此无法用一份共享实现
 * 区分「这是哪件武器」。所以 {@code AttachmentClient} 给每个命中的物品 new 一个本类，
 * 构造参数就是那个 {@link Item}；渲染时再拿它去 {@code ObjAttachmentStore} 查规则。
 * 查规则走的是带哨兵的哈希缓存，热路径开销可以忽略。
 *
 * <h2>没命中规则时必须逐项放行</h2>
 * 为了让「新加一条规则、不用重启就生效」成立，本库会接管尚未被任何 mod 认领的物品槽位
 * （见 {@code ObjAttachmentStore#isClaimUnclaimedItems()}）。这意味着原版盾牌、三叉戟、
 * 望远镜这类 {@code builtin/entity} 物品也会走到这里，所以<b>每一个</b>方法在没有规则时
 * 都必须原样落回接口默认实现——包括 {@code getCustomRenderer()} 返回原版 BEWLR、
 * {@code shouldBobAsEntity} 之类的默认值不去覆写。任何一处偷懒都会让无关物品渲染异常，
 * 这类「顺手写个 return null」的 bug 极难定位。
 */
@OnlyIn(Dist.CLIENT)
final class AttachmentItemExtensions implements IClientItemExtensions {
    /** 护甲适配器按装备槽各留一份：同一时刻只有一趟护甲在画，复用不会串数据，也方便日志定位。 */
    private static final Map<EquipmentSlot, ArmorPieceModel> ARMOR_MODELS = new EnumMap<>(EquipmentSlot.class);

    private final Item item;

    AttachmentItemExtensions(Item item) {
        this.item = item;
    }

    /** 当前生效的规则；停用 / 未命中都是 {@code null}。 */
    @Nullable
    private AttachRule rule() {
        return ObjMeshLib.attachments().ruleFor(this.item);
    }

    @Nullable
    private AttachRule armorRule(ItemStack stack) {
        AttachRule rule = ruleFor(stack);
        return rule != null && rule.kind() == AttachRule.Kind.ARMOR ? rule : null;
    }

    /**
     * 用物品栈上的真实物品查规则。
     * 我们注册的扩展可能覆盖一大片物品，而 {@link #item} 只是注册时的那个引用，
     * 两者通常一致；这里仍以栈为准，是为了兼容 {@code Equipable} 之类返回别栈的场合。
     */
    @Nullable
    private static AttachRule ruleFor(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        return ObjMeshLib.attachments().ruleFor(stack.getItem());
    }

    // ------------------------------------------------------------------
    // 手持 / GUI（武器通路）
    // ------------------------------------------------------------------

    /**
     * 只有物品模型 JSON 是 {@code "parent": "builtin/entity"} 时原版才会调这里，
     * 所以「加了规则但物品模型没改」的表现是彻底没反应 —— 命令与编辑器都会提示这一点。
     */
    @Override
    public BlockEntityWithoutLevelRenderer getCustomRenderer() {
        AttachRule rule = rule();
        if (rule == null) {
            return IClientItemExtensions.super.getCustomRenderer();
        }
        // 护甲规则默认只接管身体，图标/手持保持原样；用户显式配了 poses 才一并接管
        if (rule.kind() == AttachRule.Kind.ARMOR && !rule.hasPoses()) {
            return IClientItemExtensions.super.getCustomRenderer();
        }
        ObjItemBlockEntityRenderer renderer = AttachmentRuntime.rendererFor(rule);
        return renderer != null ? renderer : IClientItemExtensions.super.getCustomRenderer();
    }

    // ------------------------------------------------------------------
    // 护甲（身体挂点通路）
    // ------------------------------------------------------------------

    @Override
    public Model getGenericArmorModel(
            LivingEntity livingEntity, ItemStack stack, EquipmentSlot equipmentSlot,
            HumanoidModel<?> original
    ) {
        AttachRule rule = armorRule(stack);
        if (rule == null) {
            return IClientItemExtensions.super.getGenericArmorModel(livingEntity, stack, equipmentSlot, original);
        }
        ArmorPieceModel model = ARMOR_MODELS.computeIfAbsent(equipmentSlot, k -> new ArmorPieceModel());
        // 上膛前先预判这一趟是否真有要画的层：全被跳过的话，后面的纹饰 / 闪光 pass 也不能画
        model.arm(original, rule, rule.resolveSlot(stack), anyLayerDraws(rule, stack));
        return model;
    }

    @Override
    public int getDefaultDyeColor(ItemStack stack) {
        AttachRule rule = armorRule(stack);
        if (rule == null || rule.followDye()) {
            return IClientItemExtensions.super.getDefaultDyeColor(stack);
        }
        // 关掉跟随染色：给个纯白，让着色完全由规则 / 挂点的 tint 决定
        return 0xFF_FF_FF_FF;
    }

    @Override
    public int getArmorLayerTintColor(
            ItemStack stack, LivingEntity entity, ArmorMaterial.Layer layer, int layerIdx, int fallbackColor
    ) {
        AttachRule rule = armorRule(stack);
        if (rule == null) {
            return IClientItemExtensions.super.getArmorLayerTintColor(stack, entity, layer, layerIdx, fallbackColor);
        }
        int configured = rule.layerTint(layerIdx);
        if (configured != AttachColor.UNSET) {
            // 含 0：JSON 里写 "skip" 就是要把这一层整层去掉
            return configured;
        }
        if (layerIdx > 0) {
            // 我们的网格只提交一份，多出来的护甲层若照画会在同一位置叠两层
            return 0;
        }
        return layer.dyeable() ? fallbackColor : 0xFF_FF_FF_FF;
    }

    /** 依 {@link #getArmorLayerTintColor} 的同一套判定，预先把「有没有可画的层」算出来。 */
    private static boolean anyLayerDraws(AttachRule rule, ItemStack stack) {
        int layers = layerCount(stack);
        if (layers <= 0) {
            return true;    // 不是 ArmorItem 就拿不到层数，交给渲染循环自己决定
        }
        for (int i = 0; i < layers; i++) {
            if (rule.layerTint(i) != 0) {
                return true;
            }
        }
        return false;
    }

    private static int layerCount(ItemStack stack) {
        // 原版 HumanoidArmorLayer 只渲染 ArmorItem，拿不到层数就按「有一层可画」保守处理
        return stack.getItem() instanceof ArmorItem armor ? armor.getMaterial().value().layers().size() : 0;
    }
}
