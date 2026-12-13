package net.objmeshlib.internal.client.attach;

import net.minecraft.world.item.ItemDisplayContext;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.objmeshlib.api.attach.AttachAnchor;
import net.objmeshlib.api.attach.AttachRule;
import net.objmeshlib.api.render.ObjItemPose;
import org.joml.Vector3f;

import java.util.Locale;

/**
 * 可拖参数的统一视图（内部实现）。
 *
 * <p>之所以要这一层：护甲挂点存的是可变的 {@link net.objmeshlib.api.debug.DebugTransform}，
 * 而手持姿态 {@link ObjItemPose} 是<b>不可变</b>的（它要被渲染线程随时读，共享安全优先）。
 * 两者的改法完全不同，但滑杆和命令需要的是同一套「读第 n 组第 m 轴 / 写回去」的操作，
 * 于是各自包一层适配器，界面上的三行滑杆就能复用同一份代码。
 *
 * <p>写操作一律立刻落到 {@link AttachRule} 里（渲染每帧读它，所以没有「应用」这一步），
 * 并由 {@link AttachFocus#touch()} 标脏，交给 tick 节流写盘。
 */
@OnlyIn(Dist.CLIENT)
public interface AttachKnobs {
    int OFFSET = 0;
    int ROTATION = 1;
    /** 挂点侧 = 各轴缩放；姿态侧 = 包围盒锚点。 */
    int THIRD = 2;

    /** 三组的显示名（第三组语义随实现而变，所以由实现自己报）。 */
    String label(int group);

    /** 第 {@code group} 组第 {@code axis} 轴的当前值。 */
    float get(int group, int axis);

    /** 写入一个轴；实现负责标脏。 */
    void set(int group, int axis, float value);

    /** 滑杆量程（对称，±range）；锚点这类 0..1 的组用 {@link #min}/{@link #max} 覆盖。 */
    default float range(int group) {
        return switch (group) {
            case OFFSET -> 1.5F;
            case ROTATION -> 180.0F;
            default -> 4.0F;
        };
    }

    default float min(int group) {
        return group == THIRD && anchoredUnitRange() ? 0.0F : -range(group);
    }

    default float max(int group) {
        return group == THIRD && anchoredUnitRange() ? 1.0F : range(group);
    }

    /** 第三组是否落在 0..1（锚点）而不是缩放倍率。 */
    default boolean anchoredUnitRange() {
        return false;
    }

    /** 小键盘微调时的步长。 */
    default float step(int group) {
        return group == ROTATION ? 1.0F : (anchoredUnitRange() && group == THIRD ? 0.05F : 0.02F);
    }

    /** 恢复这一组的默认值。 */
    void reset();

    /** 一行摘要，给 {@code /objattach cur} 和面板底部用。 */
    String describe();

    // ------------------------------------------------------------------
    // 挂点侧
    // ------------------------------------------------------------------

    /** 护甲挂点：直接改 {@link AttachAnchor#transform()}，渲染下一帧就生效。 */
    @OnlyIn(Dist.CLIENT)
    final class AnchorKnobs implements AttachKnobs {
        private final AttachAnchor anchor;

        public AnchorKnobs(AttachAnchor anchor) {
            this.anchor = anchor;
        }

        public AttachAnchor anchor() {
            return this.anchor;
        }

        @Override
        public String label(int group) {
            return switch (group) {
                case OFFSET -> "偏移(格)";
                case ROTATION -> "旋转(度)";
                default -> "缩放";
            };
        }

        @Override
        public float min(int group) {
            return group == THIRD ? 0.02F : -range(group);
        }

        @Override
        public float max(int group) {
            return group == THIRD ? 4.0F : range(group);
        }

        @Override
        public float get(int group, int axis) {
            Vector3f v = vector(group);
            return switch (axis) {
                case 1 -> v.y;
                case 2 -> v.z;
                default -> v.x;
            };
        }

        @Override
        public void set(int group, int axis, float value) {
            Vector3f v = vector(group);
            switch (axis) {
                case 1 -> v.y = value;
                case 2 -> v.z = value;
                default -> v.x = value;
            }
            AttachFocus.touch();
        }

        private Vector3f vector(int group) {
            return switch (group) {
                case ROTATION -> this.anchor.transform().rotationRef();
                case THIRD -> this.anchor.transform().scaleRef();
                default -> this.anchor.transform().offsetRef();
            };
        }

        @Override
        public void reset() {
            this.anchor.reset();
            AttachFocus.touch();
        }

        @Override
        public String describe() {
            return this.anchor.group() + " " + this.anchor;
        }
    }

    // ------------------------------------------------------------------
    // 姿态侧
    // ------------------------------------------------------------------

    /**
     * 手持 / GUI 姿态：{@link ObjItemPose} 不可变，所以每次写都要 {@code toBuilder()} 造一份新的
     * 塞回规则。一个轴一次写会新建一个对象——只有编辑器在拖时才发生，量级可忽略。
     */
    @OnlyIn(Dist.CLIENT)
    final class PoseKnobs implements AttachKnobs {
        private final AttachRule rule;
        private final ItemDisplayContext context;

        public PoseKnobs(AttachRule rule, ItemDisplayContext context) {
            this.rule = rule;
            this.context = context;
        }

        @Override
        public boolean anchoredUnitRange() {
            return true;
        }

        @Override
        public String label(int group) {
            return switch (group) {
                case OFFSET -> "偏移(格)";
                case ROTATION -> "旋转(度)";
                default -> "锚点(0-1)";
            };
        }

        @Override
        public float get(int group, int axis) {
            ObjItemPose pose = current();
            return switch (group) {
                case ROTATION -> switch (axis) {
                    case 1 -> pose.rotY();
                    case 2 -> pose.rotZ();
                    default -> pose.rotX();
                };
                case THIRD -> switch (axis) {
                    case 1 -> pose.anchorY();
                    case 2 -> pose.anchorZ();
                    default -> pose.anchorX();
                };
                default -> switch (axis) {
                    case 1 -> pose.offsetY();
                    case 2 -> pose.offsetZ();
                    default -> pose.offsetX();
                };
            };
        }

        @Override
        public void set(int group, int axis, float value) {
            float x = get(group, 0);
            float y = get(group, 1);
            float z = get(group, 2);
            switch (axis) {
                case 1 -> y = value;
                case 2 -> z = value;
                default -> x = value;
            }
            ObjItemPose.Builder b = current().toBuilder();
            switch (group) {
                case ROTATION -> b.rotation(x, y, z);
                case THIRD -> b.anchor(x, y, z);
                default -> b.offset(x, y, z);
            }
            this.rule.putPose(this.context, b.build());
            AttachFocus.touch();
        }

        @Override
        public float range(int group) {
            return group == ROTATION ? 180.0F : 1.5F;
        }

        @Override
        public void reset() {
            this.rule.putPose(this.context, ObjItemPose.builder().fitSize(0.625F).build());
            AttachFocus.touch();
        }

        @Override
        public String describe() {
            ObjItemPose pose = current();
            return String.format(Locale.ROOT, "%s  off=%.3f,%.3f,%.3f rot=%.0f,%.0f,%.0f anchor=%.2f,%.2f,%.2f fit=%.3f scale=%.3f",
                    this.context.getSerializedName(), pose.offsetX(), pose.offsetY(), pose.offsetZ(),
                    pose.rotX(), pose.rotY(), pose.rotZ(), pose.anchorX(), pose.anchorY(), pose.anchorZ(),
                    pose.fitSize(), pose.scale());
        }

        private ObjItemPose current() {
            ObjItemPose pose = this.rule.poseFor(this.context, true);
            return pose == null ? ObjItemPose.IDENTITY : pose;
        }
    }
}
