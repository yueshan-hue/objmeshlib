package net.objmeshlib.internal.client.attach;

import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemDisplayContext;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.attach.AttachAnchor;
import net.objmeshlib.api.attach.AttachPart;
import net.objmeshlib.api.attach.AttachRule;
import net.objmeshlib.api.attach.ObjAttachmentStore;
import net.objmeshlib.api.render.ObjItemPose;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 「当前在编辑哪一条 / 哪个挂点 / 哪个显示场景」的共享状态。
 *
 * <p>命令与 GUI 编辑器必须看到同一份选中项，否则 {@code /objattach off 0 0.1 0} 调的
 * 和面板上滑杆拖的就不是同一个东西，逐帧比对会彻底失去意义。所以选中态放这里，
 * 两边都只是它的读写方。
 *
 * <p>这里只存 {@link AttachRule} 引用本身——规则对象是可变的且渲染每帧读它，
 * 因此改完立刻生效，不需要任何「应用」步骤；唯一的义务是改完调用 {@link #touch()}
 * 让存储层标脏，由 {@code AttachmentRuntime} 的 tick 节流写盘。
 */
@OnlyIn(Dist.CLIENT)
public final class AttachFocus {
    @Nullable
    private static AttachRule rule;
    @Nullable
    private static String anchorGroup;
    /** 手持通路当前编辑的显示场景。 */
    private static ItemDisplayContext context = ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;

    private AttachFocus() {
    }

    // ------------------------------------------------------------------
    // 规则
    // ------------------------------------------------------------------

    public static void setRule(@Nullable AttachRule next) {
        if (rule == next) {
            return;
        }
        rule = next;
        anchorGroup = next == null ? null : firstAnchorKey(next);
        if (next != null && next.kind() == AttachRule.Kind.HELD && !next.hasPoses()) {
            // 新建的手持规则还没有任何场景，先把当前场景建出来，免得滑杆无处可写
            next.poseFor(context, true);
        }
    }

    @Nullable
    public static AttachRule rule() {
        return rule;
    }

    /** 选中项是否还在表里（{@code reload} / {@code del} 之后可能已经成了孤儿）。 */
    public static void prune() {
        ObjAttachmentStore store = ObjMeshLib.attachments();
        if (rule != null && !store.rules().contains(rule)) {
            setRule(null);
        }
    }

    /** 取选中规则；没选中就抛带提示的异常，交给命令层统一红字播报。 */
    public static AttachRule requireRule() {
        AttachRule current = rule;
        if (current == null) {
            throw new IllegalArgumentException("还没选中规则，先 /objattach use <id|序号>（列表见 /objattach list）");
        }
        return current;
    }

    /** 按 id 或序号选中；返回给命令的回执文案。 */
    public static String select(ObjAttachmentStore store, String idOrIndex) {
        AttachRule found = store.find(idOrIndex);
        if (found == null) {
            throw new IllegalArgumentException("找不到规则「" + idOrIndex + "」，/objattach list 看现有条目");
        }
        setRule(found);
        return "已选中 " + found.id() + "（" + found.kind().key() + "）";
    }

    // ------------------------------------------------------------------
    // 挂点（护甲通路）
    // ------------------------------------------------------------------

    private static String firstAnchorKey(AttachRule target) {
        List<String> keys = new ArrayList<>(target.anchors().keySet());
        if (!keys.isEmpty()) {
            return keys.get(0);
        }
        // 刚新建的护甲规则一条挂点都没有：直接指向模型的第一根骨骼，让「填完模型就能拖」成立
        return AttachEditorScreen.boneCandidates(target).stream().findFirst().orElse(null);
    }

    public static void setAnchorGroup(@Nullable String group) {
        anchorGroup = group == null || group.isEmpty() ? AttachAnchor.FALLBACK_KEY : group;
    }

    @Nullable
    public static String anchorGroup() {
        return anchorGroup;
    }

    /** 当前挂点；没选中规则返回 {@code null}，选中了但没挑挂点时按槽位建一个默认的。 */
    @Nullable
    public static AttachAnchor anchor() {
        AttachRule current = rule;
        if (current == null) {
            return null;
        }
        if (anchorGroup == null) {
            anchorGroup = firstAnchorKey(current);
        }
        if (anchorGroup != null) {
            // 选中了但还没建过：就地建出来。编辑器的「▶」会在模型骨骼候选之间轮换，
            // 停在哪根就顺手给那根建挂点，不必先去命令行敲 anchor <名字>。
            AttachAnchor created = current.anchor(anchorGroup, true);
            if (created.part() == null) {
                created.setPart(AttachPart.defaultForSlot(current.slot()));
            }
            return created;
        }
        // 一条挂点都没有：按槽位兜底建 "*"... 让「只填模型也能立刻调」成立
        AttachAnchor created = current.anchor(AttachAnchor.FALLBACK_KEY, true);
        if (created.part() == null) {
            created.setPart(AttachPart.defaultForSlot(current.slot()));
        }
        anchorGroup = AttachAnchor.FALLBACK_KEY;
        return created;
    }

    public static AttachAnchor requireAnchor() {
        AttachAnchor anchor = anchor();
        if (anchor == null) {
            requireRule();   // 复用它的报错文案
            throw new IllegalArgumentException("这条规则还没有挂点，用 /objattach anchor <分组名> 建一个");
        }
        return anchor;
    }

    // ------------------------------------------------------------------
    // 显示场景（手持通路）
    // ------------------------------------------------------------------

    public static ItemDisplayContext context() {
        return context;
    }

    public static void setContext(ItemDisplayContext ctx) {
        if (ctx != null) {
            context = ctx;
        }
    }

    /** 当前场景对应的姿态；不存在时按 {@link AttachRule#poseFor(ItemDisplayContext, boolean)} 的继承默认值建出来。 */
    public static ObjItemPose pose() {
        AttachRule current = requireRule();
        return current.poseFor(context, true);
    }

    // ------------------------------------------------------------------
    // 落盘标记
    // ------------------------------------------------------------------

    /** 任何一次改动之后都要调用：清物品命中缓存 + 标脏（真正写盘由 tick 节流）。 */
    public static void touch() {
        ObjMeshLib.attachments().touch();
    }

    /** 给编辑器标题栏和 {@code /objattach cur} 用的一行摘要。 */
    public static String describe() {
        AttachRule current = rule;
        if (current == null) {
            return "未选中规则";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(current.id()).append("  [").append(current.kind().key()).append(']');
        if (!current.enabled()) {
            sb.append("  (停用)");
        }
        sb.append("  模型=").append(current.model());
        EquipmentSlot slot = current.slot();
        if (slot != null) {
            sb.append("  槽=").append(slot.getName());
        }
        if (current.kind() == AttachRule.Kind.ARMOR) {
            AttachAnchor anchor = anchor();
            sb.append("  挂点=").append(anchor == null ? "无" : anchor.group());
        } else {
            sb.append("  场景=").append(context.getSerializedName());
        }
        return sb.toString();
    }
}
