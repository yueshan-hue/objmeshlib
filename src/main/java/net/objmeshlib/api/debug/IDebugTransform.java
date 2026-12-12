package net.objmeshlib.api.debug;

import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * 外部可调变换（偏移 / 旋转 / 缩放）的只读视图。
 *
 * <p>本库刻意「只读取」这个接口：游戏内调试 UI 由使用方实现，
 * 只要每次渲染时提供一个实现（或往 {@link DebugConfigStore} 写入），
 * 渲染器就会把这组变换叠加到模型矩阵之上。
 */
public interface IDebugTransform {
    /** 平移，单位与模型空间一致（方块渲染里 1 = 1 格）。 */
    Vector3f offset();

    /** 欧拉旋转，角度制，顺序 X → Y → Z。 */
    Vector3f rotationEulerDegrees();

    /** 缩放，各轴独立；1 表示不缩放。 */
    Vector3f scale();

    /** 动画播放速率覆盖，返回 {@code <= 0} 表示不覆盖。 */
    default float animationSpeedOverride() {
        return -1.0F;
    }

    /** 动画时间覆盖（秒），返回 {@code NaN} 表示不覆盖（正常播放）。 */
    default float animationTimeOverride() {
        return Float.NaN;
    }

    /** 恒等变换：不产生任何影响。 */
    static IDebugTransform identity() {
        return IDENTITY;
    }

    IDebugTransform IDENTITY = new IDebugTransform() {
        @Override
        public Vector3f offset() {
            return new Vector3f();
        }

        @Override
        public Vector3f rotationEulerDegrees() {
            return new Vector3f();
        }

        @Override
        public Vector3f scale() {
            return new Vector3f(1.0F, 1.0F, 1.0F);
        }

        @Override
        public boolean isIdentity() {
            return true;
        }

        @Override
        public String toString() {
            return "DebugTransform.identity";
        }
    };

    /** 是否等价于不做任何事，渲染器据此跳过矩阵乘法。 */
    default boolean isIdentity() {
        Vector3f o = offset();
        Vector3f r = rotationEulerDegrees();
        Vector3f s = scale();
        return o.lengthSquared() < 1.0E-8F && r.lengthSquared() < 1.0E-8F
                && Math.abs(s.x - 1.0F) < 1.0E-5F && Math.abs(s.y - 1.0F) < 1.0E-5F && Math.abs(s.z - 1.0F) < 1.0E-5F;
    }

    /**
     * 把本变换叠加到 {@code poseStack} 的当前层（先平移，再旋转，最后缩放）。
     *
     * <p>刻意 <b>不</b> pushPose：原版 {@code PoseStack.translate/mulPose/scale} 都是就地修改栈顶矩阵，
     * 因此调用方自己决定这一层变换的作用范围即可，不会出现忘 pop 导致的矩阵泄漏。
     */
    default void apply(PoseStack poseStack) {
        if (isIdentity()) {
            return;
        }
        Vector3f o = offset();
        Vector3f r = rotationEulerDegrees();
        Vector3f s = scale();
        poseStack.translate(o.x, o.y, o.z);
        if (r.lengthSquared() > 1.0E-8F) {
            poseStack.mulPose(net.objmeshlib.api.math.ObjMath.eulerDegreesToQuaternion(r.x, r.y, r.z));
        }
        poseStack.scale(s.x, s.y, s.z);
    }

    /** 直接算成矩阵写入 dest（供 VBO 路径使用）。 */
    default Matrix4f applyInto(Matrix4f dest) {
        Matrix4f out = dest == null ? new Matrix4f() : dest;
        out.identity();
        if (isIdentity()) {
            return out;
        }
        Vector3f o = offset();
        Vector3f r = rotationEulerDegrees();
        Vector3f s = scale();
        out.translate(o.x, o.y, o.z);
        if (r.lengthSquared() > 1.0E-8F) {
            out.rotate(net.objmeshlib.api.math.ObjMath.eulerDegreesToQuaternion(r.x, r.y, r.z));
        }
        out.scale(s.x, s.y, s.z);
        return out;
    }
}
