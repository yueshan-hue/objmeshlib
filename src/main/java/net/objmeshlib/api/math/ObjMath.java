package net.objmeshlib.api.math;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * 库内共用的小线性代数工具。刻意保持无状态、无原版依赖，方便单元测试。
 */
public final class ObjMath {
    /** 度转弧度。 */
    public static final float DEG_TO_RAD = (float) (Math.PI / 180.0);
    /** 判断浮点近似相等的默认容差。 */
    public static final float EPSILON = 1.0E-5F;
    /** 顶点量化精度：位置 / 法线 / UV 都按 1/QUANT_SCALE 取整后作为去重 key。 */
    public static final int QUANT_SCALE = 10000;

    private ObjMath() {
    }

    /**
     * 欧拉角（角度制）转四元数，顺序 X → Y → Z，
     * 与原版 {@code ItemTransform#apply} 里连续 {@code mulPose(XP/YP/ZP)} 的语义一致，
     * 保证 OBJ 动画和原版 display 变换混用时旋转方向可预期。
     */
    public static Quaternionf eulerDegreesToQuaternion(float x, float y, float z) {
        Quaternionf q = new Quaternionf();
        if (x != 0.0F) {
            q.rotateX(x * DEG_TO_RAD);
        }
        if (y != 0.0F) {
            q.rotateY(y * DEG_TO_RAD);
        }
        if (z != 0.0F) {
            q.rotateZ(z * DEG_TO_RAD);
        }
        return q;
    }

    /** 四元数转欧拉角（弧度），顺序 XYZ，与 {@link Quaternionf#rotationXYZ} 互逆。 */
    public static Vector3f quaternionToEulerRadians(Quaternionf q) {
        // JOML 1.10.5 的 Matrix4f 没有 rotationQuaternion / normalizeRotation，
        // 而 Quaternionf 自带 getEulerAnglesXYZ，直接用它更短也少一次矩阵分配。
        return q.getEulerAnglesXYZ(new Vector3f());
    }

    /** 四元数转欧拉角（角度制），供调试 UI 直接显示。 */
    public static Vector3f quaternionToEulerDegrees(Quaternionf q) {
        Vector3f r = quaternionToEulerRadians(q);
        float toDeg = 1.0F / DEG_TO_RAD;
        return r.mul(toDeg);
    }

    /**
     * TRS 组合为列主序 4x4 矩阵（与 JOML / 原版着色器一致）。
     *
     * <p>语义为 {@code M = T * R * S}，即先缩放、再旋转、最后平移，
     * 与 JOML 惯用的 {@code new Matrix4f().translate().rotate().scale()} 链式写法等价。
     * 任一参数为 {@code null} 表示该分量取恒等值。
     */
    public static Matrix4f composeTRS(Vector3f translation, Quaternionf rotation, Vector3f scale, Matrix4f dest) {
        Matrix4f out = dest == null ? new Matrix4f() : dest;
        out.identity();
        if (translation != null) {
            out.translate(translation.x, translation.y, translation.z);
        }
        if (rotation != null) {
            out.rotate(rotation);
        }
        if (scale != null) {
            out.scale(scale.x, scale.y, scale.z);
        }
        return out;
    }

    /**
     * 从 4x4 矩阵提取旋转部分对应的法线变换矩阵（左上 3x3 的逆转置）。
     *
     * <p>含非均匀缩放时，直接用旋转矩阵变换法线会得到错误结果，必须走逆转置。
     * 若矩阵不可逆则退化为原 3x3。
     */
    public static Matrix4f normalMatrix(Matrix4f modelView, Matrix4f dest) {
        Matrix4f out = dest == null ? new Matrix4f() : dest;
        out.set(modelView);
        try {
            // JOML 的 invert() 就地求逆，奇异矩阵直接抛异常，因此需要兜底
            out.invert();
            out.transpose3x3();
        } catch (RuntimeException e) {
            // 不可逆（例如某轴缩放为 0）：退化为原 3x3，至少不会把模型画飞
            return out.set(modelView).transpose3x3();
        }
        // 平移分量不参与法线变换，清零避免误用（JOML 的 set 参数顺序是 column, row）
        out.set(3, 0, 0.0F);
        out.set(3, 1, 0.0F);
        out.set(3, 2, 0.0F);
        return out;
    }

    /** 用 4x4 仿射矩阵变换点（w=1）。 */
    public static Vector3f transformPoint(Matrix4f m, float x, float y, float z, Vector3f dest) {
        Vector4f v = new Vector4f(x, y, z, 1.0F);
        m.transform(v);
        Vector3f out = dest == null ? new Vector3f() : dest;
        return out.set(v.x, v.y, v.z);
    }

    /** 用 4x4 矩阵变换方向向量（w=0），结果归一化。 */
    public static Vector3f transformDirection(Matrix4f m, float x, float y, float z, Vector3f dest) {
        Vector4f v = new Vector4f(x, y, z, 0.0F);
        m.transform(v);
        Vector3f out = dest == null ? new Vector3f() : dest;
        out.set(v.x, v.y, v.z);
        if (out.lengthSquared() > EPSILON) {
            out.normalize();
        }
        return out;
    }

    /** 线性插值。 */
    public static float lerp(float from, float to, float t) {
        return from + (to - from) * t;
    }

    /** 向量线性插值，写入 dest。 */
    public static Vector3f lerp(Vector3f from, Vector3f to, float t, Vector3f dest) {
        Vector3f out = dest == null ? new Vector3f() : dest;
        out.x = from.x + (to.x - from.x) * t;
        out.y = from.y + (to.y - from.y) * t;
        out.z = from.z + (to.z - from.z) * t;
        return out;
    }

    /**
     * 四元数球面线性插值（匀速），写入 dest。
     */
    public static Quaternionf slerp(Quaternionf from, Quaternionf to, float t, Quaternionf dest) {
        Quaternionf out = dest == null ? new Quaternionf() : dest;
        out.identity();
        from.slerp(to, t, out);
        return out;
    }

    /**
     * 带最短路径修正的归一化线性插值（nlerp）：比 slerp 便宜，姿态差异不大时视觉等价，
     * 是本库旋转关键帧的默认插值方式。
     */
    public static Quaternionf nlerp(Quaternionf from, Quaternionf to, float t, Quaternionf dest) {
        Quaternionf out = dest == null ? new Quaternionf() : dest;
        // 点积为负说明两四元数在球面异侧，取反才能走短弧
        float dot = from.x * to.x + from.y * to.y + from.z * to.z + from.w * to.w;
        float sign = dot < 0.0F ? -1.0F : 1.0F;
        out.x = from.x + t * (sign * to.x - from.x);
        out.y = from.y + t * (sign * to.y - from.y);
        out.z = from.z + t * (sign * to.z - from.z);
        out.w = from.w + t * (sign * to.w - from.w);
        if (out.lengthSquared() > EPSILON) {
            out.normalize();
        } else {
            out.identity();
        }
        return out;
    }

    /** 把 [0,1] 的 UV 钳进纹理像素中心，避免 1 像素接缝渗色（可选功能，默认关闭）。 */
    public static Vector2f insetUv(float u, float v, float texWidth, float texHeight, Vector2f dest) {
        Vector2f out = dest == null ? new Vector2f() : dest;
        float hu = 0.5F / Math.max(1.0F, texWidth);
        float hv = 0.5F / Math.max(1.0F, texHeight);
        return out.set(Math.clamp(u, hu, 1.0F - hu), Math.clamp(v, hv, 1.0F - hv));
    }
}
