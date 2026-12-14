package net.objmeshlib.internal.mesh;

import net.objmeshlib.api.math.ObjMath;
import net.objmeshlib.api.mesh.ObjBounds;
import net.objmeshlib.api.mesh.ObjGeometry;
import org.joml.Vector3f;
import org.jetbrains.annotations.ApiStatus;

/**
 * 交错顶点累加器 + 量化去重哈希表（内部实现）。
 *
 * <p>从 {@code obj.ObjParser} 里抽出来，让 OBJ 与 BBModel 两条解析链共用同一份
 * 顶点布局约定（{@link ObjGeometry#STRIDE_FLOATS}：{@code x,y,z,nx,ny,nz,u,v}），
 * 避免两套去重逻辑各写各的。
 *
 * <h2>去重规则</h2>
 * key 是量化后的 8 个整数（{@link ObjMath#QUANT_SCALE} 精度），
 * 位置 / 法线 / UV 全部一致才复用同一顶点：三角形数量不变，只是顶点表变小。
 * 表结构是「链式开链」—— {@code table[bucket]} 存 index+1，0 为空桶。
 */
@ApiStatus.Internal
public final class VertexTable {
    private static final int INITIAL_BUCKETS = 1024;
    private static final int INITIAL_VERTICES = 64;

    private final boolean deduplicate;
    private float[] data;
    private int[] quantized;
    private int vertexCount;
    private int reused;
    private int[] table;
    private int[] chain;

    public VertexTable(boolean deduplicate) {
        this.deduplicate = deduplicate;
        int floats = INITIAL_VERTICES * ObjGeometry.STRIDE_FLOATS;
        this.data = new float[floats];
        this.quantized = new int[floats];
        this.table = new int[INITIAL_BUCKETS];
        this.chain = new int[INITIAL_VERTICES];
    }

    public int vertexCount() {
        return this.vertexCount;
    }

    public int reused() {
        return this.reused;
    }

    public int add(float px, float py, float pz, float nx, float ny, float nz, float u, float v) {
        int q0 = quantize(px);
        int q1 = quantize(py);
        int q2 = quantize(pz);
        int q3 = quantize(nx);
        int q4 = quantize(ny);
        int q5 = quantize(nz);
        int q6 = quantize(u);
        int q7 = quantize(v);
        if (this.deduplicate) {
            int bucket = hash(q0, q1, q2, q3, q4, q5, q6, q7) & (this.table.length - 1);
            for (int node = this.table[bucket] - 1; node >= 0; node = this.chain[node] - 1) {
                int o = node * ObjGeometry.STRIDE_FLOATS;
                if (this.quantized[o] == q0 && this.quantized[o + 1] == q1 && this.quantized[o + 2] == q2
                        && this.quantized[o + 3] == q3 && this.quantized[o + 4] == q4 && this.quantized[o + 5] == q5
                        && this.quantized[o + 6] == q6 && this.quantized[o + 7] == q7) {
                    this.reused++;
                    return node;
                }
            }
        }
        growIfNeeded();
        int index = this.vertexCount++;
        int o = index * ObjGeometry.STRIDE_FLOATS;
        this.data[o] = px;
        this.data[o + 1] = py;
        this.data[o + 2] = pz;
        this.data[o + 3] = nx;
        this.data[o + 4] = ny;
        this.data[o + 5] = nz;
        this.data[o + 6] = u;
        this.data[o + 7] = v;
        this.quantized[o] = q0;
        this.quantized[o + 1] = q1;
        this.quantized[o + 2] = q2;
        this.quantized[o + 3] = q3;
        this.quantized[o + 4] = q4;
        this.quantized[o + 5] = q5;
        this.quantized[o + 6] = q6;
        this.quantized[o + 7] = q7;
        if (this.deduplicate) {
            // 必须在 growIfNeeded 之后重算桶号：rehash 可能已经换掉了 table 长度
            int bucket = hash(q0, q1, q2, q3, q4, q5, q6, q7) & (this.table.length - 1);
            this.chain[index] = this.table[bucket];
            this.table[bucket] = index + 1;
        }
        return index;
    }

    public float[] toFloatArray() {
        float[] out = new float[this.vertexCount * ObjGeometry.STRIDE_FLOATS];
        System.arraycopy(this.data, 0, out, 0, out.length);
        return out;
    }

    /** 遍历已提交的顶点求包围盒；{@code vertices} 是 {@link #toFloatArray()} 的结果。 */
    public static ObjBounds computeBounds(float[] vertices) {
        if (vertices.length < ObjGeometry.STRIDE_FLOATS) {
            return ObjBounds.EMPTY;
        }
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        float maxZ = -Float.MAX_VALUE;
        for (int i = 0; i < vertices.length; i += ObjGeometry.STRIDE_FLOATS) {
            float x = vertices[i];
            float y = vertices[i + 1];
            float z = vertices[i + 2];
            if (x < minX) {
                minX = x;
            }
            if (y < minY) {
                minY = y;
            }
            if (z < minZ) {
                minZ = z;
            }
            if (x > maxX) {
                maxX = x;
            }
            if (y > maxY) {
                maxY = y;
            }
            if (z > maxZ) {
                maxZ = z;
            }
        }
        return new ObjBounds(new Vector3f(minX, minY, minZ), new Vector3f(maxX, maxY, maxZ));
    }

    private void growIfNeeded() {
        int neededFloats = (this.vertexCount + 1) * ObjGeometry.STRIDE_FLOATS;
        if (neededFloats > this.data.length) {
            int capacity = this.data.length;
            while (capacity < neededFloats) {
                capacity <<= 1;
            }
            float[] biggerData = new float[capacity];
            System.arraycopy(this.data, 0, biggerData, 0, this.data.length);
            this.data = biggerData;
            int[] biggerQuantized = new int[capacity];
            System.arraycopy(this.quantized, 0, biggerQuantized, 0, this.quantized.length);
            this.quantized = biggerQuantized;
        }
        if (this.vertexCount >= this.chain.length) {
            int[] biggerChain = new int[Math.max(this.vertexCount + 1, this.chain.length * 2)];
            System.arraycopy(this.chain, 0, biggerChain, 0, this.chain.length);
            this.chain = biggerChain;
        }
        if (this.deduplicate && this.vertexCount * 2 > this.table.length) {
            rehash(Math.max(INITIAL_BUCKETS, this.table.length * 2));
        }
    }

    /** 扩容后重建桶链（chain 的内容按新桶序重排）。 */
    private void rehash(int newLength) {
        int[] newTable = new int[newLength];
        for (int i = 0; i < this.vertexCount; i++) {
            int o = i * ObjGeometry.STRIDE_FLOATS;
            int bucket = hash(this.quantized[o], this.quantized[o + 1], this.quantized[o + 2], this.quantized[o + 3],
                    this.quantized[o + 4], this.quantized[o + 5], this.quantized[o + 6], this.quantized[o + 7]) & (newLength - 1);
            this.chain[i] = newTable[bucket];
            newTable[bucket] = i + 1;
        }
        this.table = newTable;
    }

    private static int hash(int a, int b, int c, int d, int e, int f, int g, int h) {
        int result = a;
        result = result * 1000003 + b;
        result = result * 1000003 + c;
        result = result * 1000003 + d;
        result = result * 1000003 + e;
        result = result * 1000003 + f;
        result = result * 1000003 + g;
        result = result * 1000003 + h;
        result ^= result >>> 16;
        return result & 0x7FFF_FFFF;
    }

    private static int quantize(float value) {
        return Math.round(value * ObjMath.QUANT_SCALE);
    }
}
