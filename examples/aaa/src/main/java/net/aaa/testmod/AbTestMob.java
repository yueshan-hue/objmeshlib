package net.aaa.testmod;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.util.GeckoLibUtil;

/**
 * A/B 对照专用测试怪（{@code docs/ROADMAP.md} 1.4.0 §1.2 的验收载体）。
 *
 * <p>刻意做成「零自治」：没有 AI 目标、没有移动速度、不 breeding。姿态完全由
 * {@link AbTestProbe} 逐帧写死，这样同一份几何在 GeckoLib 渲染器和本桥渲染器里
 * 拿到的输入（body yaw 及其帧间值、{@code getScale()}、{@code deathTime}、
 * {@code walkAnimation}）才可能完全相同——否则对不上账的时候分不清是矩阵错还是 AI 抖。
 *
 * <p>它同时是 {@link GeoEntity}：GeckoLib 一侧要有它才跑得起来。控制器注册表<b>留空</b>，
 * 于是 GL 停在绑定姿态；本桥一侧压根不绑动画资源，两边都是绑定姿态，
 * 对撞的就只剩「实体变换矩阵链 + 骨骼链 + 顶点镜像」这一件事。
 * 剪辑数值正确性另有方块通路的定格取证（{@code AaaDevProbe} 的 geo 段）兜底。
 */
public final class AbTestMob extends Animal implements GeoEntity {
    /** 幼体整体缩放。走 {@link #getScale()}，GL 与本桥是同一条矩阵步。 */
    public static final float BABY_SCALE = 0.75F;

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);

    public AbTestMob(EntityType<? extends AbTestMob> type, Level level) {
        super(type, level);
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.0D)
                .add(Attributes.FOLLOW_RANGE, 8.0D);
    }

    /** 空 AI：不许自己转身、不许走。 */
    @Override
    protected void registerGoals() {
    }

    @Override
    public boolean isFood(ItemStack stack) {
        return false;
    }

    @Override
    public @Nullable AgeableMob getBreedOffspring(ServerLevel level, AgeableMob other) {
        return null;
    }

    /** 幼体缩放挂这里：两边读的都是这个虚方法，不需要各自的渲染器再特判。 */
    @Override
    public float getScale() {
        return super.getScale() * (isBaby() ? BABY_SCALE : 1.0F);
    }

    // —— GeoEntity：留空控制器 = 绑定姿态（getTick 由 GeoEntity 默认实现给出）——

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.cache;
    }
}
