package net.objmeshlib.api.debug;

import com.google.gson.JsonObject;
import net.objmeshlib.api.math.ObjMath;
import org.joml.Vector3f;

/**
 * {@link IDebugTransform} 的可变实现，带 JSON 读写，供调试 UI 直接改字段。
 *
 * <p>单位约定：{@code offset} 与模型空间一致（用 {@code presetBlockbench()} 解析的模型里 1 = 1 格），
 * {@code rotation} 为角度制，顺序 X → Y → Z，与原版 display 变换一致。
 */
public final class DebugTransform implements IDebugTransform {
    private final Vector3f offset = new Vector3f();
    private final Vector3f rotation = new Vector3f();
    private final Vector3f scale = new Vector3f(1.0F, 1.0F, 1.0F);
    private float animationSpeed = -1.0F;   // <=0 表示不覆盖
    private float animationTime = Float.NaN; // NaN 表示不覆盖
    private boolean enabled = true;          // 关掉即完全等价于恒等变换，便于调试时快速对比

    public DebugTransform() {
    }

    public DebugTransform(IDebugTransform source) {
        copyFrom(source);
    }

    @Override
    public Vector3f offset() {
        return new Vector3f(this.offset);
    }

    @Override
    public Vector3f rotationEulerDegrees() {
        return new Vector3f(this.rotation);
    }

    @Override
    public Vector3f scale() {
        return new Vector3f(this.scale);
    }

    @Override
    public float animationSpeedOverride() {
        return this.enabled ? this.animationSpeed : -1.0F;
    }

    @Override
    public float animationTimeOverride() {
        return this.enabled ? this.animationTime : Float.NaN;
    }

    public boolean enabled() {
        return this.enabled;
    }

    public DebugTransform setEnabled(boolean enabled) {
        this.enabled = enabled;
        return this;
    }

    /** 直接改内部向量（不复制），渲染热路径避免分配时用。 */
    public Vector3f offsetRef() {
        return this.offset;
    }

    public Vector3f rotationRef() {
        return this.rotation;
    }

    public Vector3f scaleRef() {
        return this.scale;
    }

    public DebugTransform setOffset(float x, float y, float z) {
        this.offset.set(x, y, z);
        return this;
    }

    public DebugTransform setRotation(float xDeg, float yDeg, float zDeg) {
        this.rotation.set(xDeg, yDeg, zDeg);
        return this;
    }

    public DebugTransform setScale(float x, float y, float z) {
        this.scale.set(x, y, z);
        return this;
    }

    public DebugTransform setUniformScale(float s) {
        return setScale(s, s, s);
    }

    /** 设置动画速率覆盖；传 {@code <=0} 取消覆盖。 */
    public DebugTransform setAnimationSpeed(float speed) {
        this.animationSpeed = speed;
        return this;
    }

    /** 冻结 / 拖动动画时间；传 {@code Float.NaN} 恢复自动播放。 */
    public DebugTransform setAnimationTime(float seconds) {
        this.animationTime = seconds;
        return this;
    }

    /** 回到不产生任何影响的状态。 */
    public DebugTransform reset() {
        this.offset.set(0.0F, 0.0F, 0.0F);
        this.rotation.set(0.0F, 0.0F, 0.0F);
        this.scale.set(1.0F, 1.0F, 1.0F);
        this.animationSpeed = -1.0F;
        this.animationTime = Float.NaN;
        this.enabled = true;
        return this;
    }

    public DebugTransform copyFrom(IDebugTransform other) {
        if (other == null || other == IDebugTransform.identity()) {
            return reset();
        }
        this.offset.set(other.offset());
        this.rotation.set(other.rotationEulerDegrees());
        this.scale.set(other.scale());
        this.animationSpeed = other.animationSpeedOverride();
        this.animationTime = other.animationTimeOverride();
        this.enabled = true;
        return this;
    }

    @Override
    public boolean isIdentity() {
        return !this.enabled
                || (this.offset.lengthSquared() < 1.0E-8F
                && this.rotation.lengthSquared() < 1.0E-8F
                && Math.abs(this.scale.x - 1.0F) < 1.0E-5F
                && Math.abs(this.scale.y - 1.0F) < 1.0E-5F
                && Math.abs(this.scale.z - 1.0F) < 1.0E-5F
                && this.animationSpeed <= 0.0F
                && Float.isNaN(this.animationTime));
    }

    /** 序列化到 JSON（数值统一保留 4 位小数，方便手改文件）。 */
    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("enabled", this.enabled);
        o.add("offset", vector(this.offset));
        o.add("rotation", vector(this.rotation));
        o.add("scale", vector(this.scale));
        if (this.animationSpeed > 0.0F) {
            o.addProperty("animationSpeed", round(this.animationSpeed));
        }
        if (!Float.isNaN(this.animationTime)) {
            o.addProperty("animationTime", round(this.animationTime));
        }
        return o;
    }

    /** 从 JSON 读回；缺字段即取默认值，多余字段忽略（向前兼容）。 */
    public DebugTransform fromJson(JsonObject o) {
        reset();
        if (o == null) {
            return this;
        }
        readVector(o, "offset", this.offset);
        readVector(o, "rotation", this.rotation);
        readVector(o, "scale", this.scale, 1.0F);
        if (o.has("animationSpeed") && !o.get("animationSpeed").isJsonNull()) {
            this.animationSpeed = o.get("animationSpeed").getAsFloat();
        }
        if (o.has("animationTime") && !o.get("animationTime").isJsonNull()) {
            this.animationTime = o.get("animationTime").getAsFloat();
        }
        if (o.has("enabled")) {
            this.enabled = o.get("enabled").getAsBoolean();
        }
        return this;
    }

    private static JsonObject vector(Vector3f v) {
        JsonObject o = new JsonObject();
        o.addProperty("x", round(v.x));
        o.addProperty("y", round(v.y));
        o.addProperty("z", round(v.z));
        return o;
    }

    private static void readVector(JsonObject o, String key, Vector3f dest) {
        readVector(o, key, dest, 0.0F);
    }

    private static void readVector(JsonObject o, String key, Vector3f dest, float fallback) {
        if (!o.has(key) || !o.get(key).isJsonObject()) {
            dest.set(fallback, fallback, fallback);
            return;
        }
        JsonObject v = o.getAsJsonObject(key);
        dest.set(num(v, "x", fallback), num(v, "y", fallback), num(v, "z", fallback));
    }

    private static float num(JsonObject o, String key, float fallback) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsFloat() : fallback;
    }

    private static float round(float v) {
        return Math.round(v * 10000.0F) / 10000.0F;
    }

    /** 用弧度输出，便于外部 UI 直接显示。 */
    public Vector3f rotationRadians() {
        return new Vector3f(this.rotation).mul(ObjMath.DEG_TO_RAD);
    }

    @Override
    public String toString() {
        return "DebugTransform{offset=" + this.offset + ", rot=" + this.rotation + ", scale=" + this.scale
                + ", speed=" + this.animationSpeed + ", time=" + this.animationTime + ", on=" + this.enabled + '}';
    }
}
