package net.objmeshlib.api.mesh;

import org.joml.Vector3f;

/**
 * 轴对齐包围盒（AABB），不可变。
 *
 * <p>由 {@link ObjGeometry} 在解析阶段一次性算出，供外部做：
 * <ul>
 *     <li>调试 UI 的取景 / 自动缩放</li>
 *     <li>射线拾取、碰撞粗测</li>
 *     <li>把模型归一化到指定尺寸（{@link #radius()}）</li>
 * </ul>
 */
public final class ObjBounds {
    public static final ObjBounds EMPTY = new ObjBounds(new Vector3f(), new Vector3f());

    private final Vector3f min;
    private final Vector3f max;

    public ObjBounds(Vector3f min, Vector3f max) {
        this.min = new Vector3f(min);
        this.max = new Vector3f(max);
    }

    public Vector3f min() {
        return new Vector3f(this.min);
    }

    public Vector3f max() {
        return new Vector3f(this.max);
    }

    public float minX() {
        return this.min.x;
    }

    public float minY() {
        return this.min.y;
    }

    public float minZ() {
        return this.min.z;
    }

    public float maxX() {
        return this.max.x;
    }

    public float maxY() {
        return this.max.y;
    }

    public float maxZ() {
        return this.max.z;
    }

    /** 各轴尺寸。 */
    public Vector3f size() {
        return new Vector3f(this.max).sub(this.min);
    }

    /** 几何中心。 */
    public Vector3f center() {
        return new Vector3f(
                (this.min.x + this.max.x) * 0.5F,
                (this.min.y + this.max.y) * 0.5F,
                (this.min.z + this.max.z) * 0.5F
        );
    }

    /** 从中心到最远角的距离，可用于自动缩放。 */
    public float radius() {
        return size().length() * 0.5F;
    }

    public boolean contains(float x, float y, float z) {
        return x >= this.min.x && x <= this.max.x
                && y >= this.min.y && y <= this.max.y
                && z >= this.min.z && z <= this.max.z;
    }

    /** 返回包含本盒子与给定盒子的最小盒子（本对象不变）。 */
    public ObjBounds merge(ObjBounds other) {
        if (other == null || other == EMPTY) {
            return this;
        }
        return new ObjBounds(
                new Vector3f(Math.min(this.min.x, other.min.x), Math.min(this.min.y, other.min.y), Math.min(this.min.z, other.min.z)),
                new Vector3f(Math.max(this.max.x, other.max.x), Math.max(this.max.y, other.max.y), Math.max(this.max.z, other.max.z))
        );
    }

    @Override
    public String toString() {
        return "ObjBounds{min=" + this.min + ", max=" + this.max + '}';
    }
}
