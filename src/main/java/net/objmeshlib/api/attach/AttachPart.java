package net.objmeshlib.api.attach;

import net.minecraft.world.entity.EquipmentSlot;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * 原版人形模型上可当「挂点骨骼」的部件。
 *
 * <p>护甲不是把一个模型整体摆上去就完事：走路时手臂要跟着摆、低头时头盔要跟着转。
 * 要做到这一点，唯一的可靠办法是借用原版已经算好的部件矩阵
 * （{@code HumanoidModel.head}/{@code body}/{@code rightArm}… 的
 * {@code translateAndRotate}）。本枚举就是那些部件的稳定名字，也是参考文件里
 * {@code "part"} 字段能填的全部值。
 *
 * <p>名字与 Blockbench 默认骨骼名保持一致（{@code right_arm} 下划线形式），
 * 因此从 Blockbench 工程里抄过来的分组名可以直接用；{@link #parse(String)}
 * 同时接受驼峰、连字符与大写写法。
 */
@OnlyIn(Dist.CLIENT)
public enum AttachPart {
    /** 头（原版护甲的第一层就是它，尺寸贴合头皮）。 */
    HEAD("head", "头"),
    /** 帽层：与头同轴但比头大一号，原版用来叠「外层装饰」，适合放盔缨、天线。 */
    HAT("hat", "帽层"),
    /** 躯干。 */
    BODY("body", "身体"),
    /** 右臂（以玩家自身左右为准，与主手无关）。 */
    RIGHT_ARM("right_arm", "右臂"),
    /** 左臂。 */
    LEFT_ARM("left_arm", "左臂"),
    /** 右腿。 */
    RIGHT_LEG("right_leg", "右腿"),
    /** 左腿。 */
    LEFT_LEG("left_leg", "左腿"),
    /**
     * 根坐标系：不跟随任何部件，直接落在实体原点。
     * 适合背包、悬浮装置这类「不跟着四肢摆动」的附件。
     */
    ROOT("root", "根（不跟骨骼）");

    /** Blockbench 风格的骨骼名，也是写进 JSON 的标准形式。 */
    private final String bone;
    /** 中文显示名，给游戏内编辑器下拉框用。 */
    private final String label;

    AttachPart(String bone, String label) {
        this.bone = bone;
        this.label = label;
    }

    public String bone() {
        return this.bone;
    }

    public String label() {
        return this.label;
    }

    /** 宽松解析：{@code right_arm} / {@code rightArm} / {@code RIGHT-ARM} / {@code 右臂} 都认。 */
    @Nullable
    public static AttachPart parse(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String key = raw.trim().toLowerCase(Locale.ROOT).replace("-", "_").replace(" ", "_");
        if (key.isEmpty()) {
            return null;
        }
        for (AttachPart part : values()) {
            if (part.bone.equals(key) || key.equals(part.name().toLowerCase(Locale.ROOT))
                    || key.equals(part.label())) {
                return part;
            }
        }
        // 常见简写
        return switch (key) {
            case "arm_right", "rarm", "armr" -> RIGHT_ARM;
            case "arm_left", "larm", "arml" -> LEFT_ARM;
            case "leg_right", "rleg", "legr" -> RIGHT_LEG;
            case "leg_left", "lleg", "legl" -> LEFT_LEG;
            case "torso", "chest" -> BODY;
            case "helmet", "helm" -> HEAD;
            case "none", "world" -> ROOT;
            default -> null;
        };
    }

    /**
     * 某个装备槽的原版护甲会显示哪些部件（见 {@code HumanoidArmorLayer#setPartVisibility}）。
     * 用作规则里没写 {@code "part"} 时的兜底，保证「填了模型就能穿对位置」。
     */
    public static AttachPart defaultForSlot(@Nullable EquipmentSlot slot) {
        if (slot == null) {
            return BODY;
        }
        return switch (slot) {
            case HEAD -> HEAD;
            case LEGS, FEET -> RIGHT_LEG;
            default -> BODY;
        };
    }

    /** 该部件是否属于「上半身」——手臂类部件在躯干规则里最常见。 */
    public boolean isArm() {
        return this == RIGHT_ARM || this == LEFT_ARM;
    }
}
