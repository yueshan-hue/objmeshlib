package net.objmeshlib.internal.gpu;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.mesh.ObjMaterial;
import net.objmeshlib.api.mesh.ObjMaterialGroup;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.List;
import org.jetbrains.annotations.ApiStatus;

/**
 * 一份网格在显存里的驻留形态（内部实现）。
 *
 * <h2>为什么「每个材质分组一个 VBO」</h2>
 * 骨骼动画给每个分组的是不同的模型矩阵，而 VBO 路径靠 {@code drawWithShader(modelView, ...)}
 * 切换矩阵；把全部塞进一个 VBO 就没法逐骨骼变换。因此按分组切分：
 * 一次 {@code glBindVertexArray} + 一次 {@code glDrawElements} 画完一个分组，
 * 分组数通常等于「材质数 × 骨骼数」，对模型级物品来说完全可接受。
 *
 * <h2>顶点格式</h2>
 * 固定用 {@link DefaultVertexFormat#NEW_ENTITY}，因为原版所有 entity/item 图层的
 * {@code RenderType} 都声明了这套格式与 {@link VertexFormat.Mode#QUADS}。
 * 由于 {@code QUADS} 的索引数是 {@code vertices / 4 * 6}，
 * 每个三角形必须写成「退化四边形」{@code (a, b, c, c)}，否则会整批丢失。
 *
 * <h2>线程</h2>
 * {@link #prebuild(ObjGeometry)} 只做 CPU 侧装箱（申请堆外内存，不碰 GL），可以在重载的异步线程跑；
 * {@link #upload()} / {@link #release()} 会创建/删除 GL 对象，必须在渲染线程。
 */
@ApiStatus.Internal
public final class CachedMeshBuffers {
    /** 烘进顶点的光照：全亮（block 15 + sky 15）。VBO 路径不做动态光照，见类注释。 */
    public static final int BAKED_LIGHT = 0x00F000F0;

    private final ObjGeometry geometry;
    @Nullable
    private MeshData[] pending;
    @Nullable
    private VertexBuffer[] buffers;
    private int triangles;
    private long bytes;

    private CachedMeshBuffers(ObjGeometry geometry) {
        this.geometry = geometry;
    }

    public ObjGeometry geometry() {
        return this.geometry;
    }

    /** 已经上传完成、可以直接 draw。 */
    public boolean ready() {
        return this.buffers != null;
    }

    public int groupCount() {
        return this.geometry.groups().size();
    }

    public int triangles() {
        return this.triangles;
    }

    /** 顶点 + 索引的粗略字节占用，供统计/调试面板显示。 */
    public long bytes() {
        return this.bytes;
    }

    /**
     * 阶段一：把每个分组装箱成 {@link MeshData}。
     * 没有 GL 调用，可在资源重载的准备线程执行。
     */
    public static CachedMeshBuffers prebuild(ObjGeometry geometry) {
        CachedMeshBuffers buffers = new CachedMeshBuffers(geometry);
        List<ObjMaterialGroup> groups = geometry.groups();
        MeshData[] built = new MeshData[groups.size()];
        float[] vertices = geometry.vertices();
        int totalTriangles = 0;
        long totalBytes = 0;
        int stride = DefaultVertexFormat.NEW_ENTITY.getVertexSize();
        for (int i = 0; i < groups.size(); i++) {
            ObjMaterialGroup group = groups.get(i);
            int triangleCount = group.triangleCount();
            if (triangleCount == 0) {
                continue;
            }
            totalTriangles += triangleCount;
            // QUADS 每三角形 4 个顶点，索引由原版顺序索引缓冲隐式生成，因此只算顶点内存
            totalBytes += (long) triangleCount * 4 * stride;

            BufferBuilder builder = new BufferBuilder(
                    new ByteBufferBuilder(Math.max(256, triangleCount * 4 * stride)),
                    VertexFormat.Mode.QUADS,
                    DefaultVertexFormat.NEW_ENTITY
            );
            ObjMaterial material = group.material();
            int color = material.vertexColorARGB(material.hasColorTexture());
            int[] indices = group.triangleIndices();
            for (int t = 0; t < triangleCount; t++) {
                int a = indices[t * 3];
                int b = indices[t * 3 + 1];
                int c = indices[t * 3 + 2];
                putVertex(builder, vertices, a, color);
                putVertex(builder, vertices, b, color);
                putVertex(builder, vertices, c, color);
                // 第四个顶点重复第三个：原版 QUADS 索引 (0,1,2,0,2,3) 里第二块三角形退化为零面积
                putVertex(builder, vertices, c, color);
            }
            built[i] = builder.build();
        }
        buffers.pending = built;
        buffers.triangles = totalTriangles;
        buffers.bytes = totalBytes;
        return buffers;
    }

    private static void putVertex(VertexConsumer out, float[] vertices, int index, int color) {
        int o = index * ObjGeometry.STRIDE_FLOATS;
        out.addVertex(
                vertices[o], vertices[o + 1], vertices[o + 2],
                color,
                vertices[o + 6], vertices[o + 7],
                OverlayTexture.NO_OVERLAY,
                BAKED_LIGHT,
                vertices[o + 3], vertices[o + 4], vertices[o + 5]
        );
    }

    /**
     * 阶段二：真正建 VBO 并上传（渲染线程）。
     *
     * <p><b>逐个 bind 是必须的，不是画蛇添足。</b>{@code VertexBuffer#upload} 内部只绑
     * {@code GL_ARRAY_BUFFER} / {@code GL_ELEMENT_ARRAY_BUFFER} 再写数据，从不切换 VAO；
     * 而「顶点属性指针」和「元素缓冲」都是 <i>绑定时被记录进当前 VAO</i> 的状态。少这一次
     * {@code bind()}，属性会配到别人（通常是默认 VAO 0）名下，自己的 VAO 则既没有可用属性、
     * 也没有索引缓冲，随后 {@code glDrawElements} 就在驱动里解引用空索引缓冲——NVIDIA 表现为
     * {@code EXCEPTION_ACCESS_VIOLATION}，栈停在 {@code nvoglv64.dll}，Java 侧看不出任何异常。
     * 原版 {@code ChunkRenderDispatcher} 那几处也都是 {@code bind()} 紧跟 {@code upload()}。
     */
    public void upload() {
        if (this.buffers == null) {
            this.buffers = new VertexBuffer[this.geometry.groups().size()];
        }
        MeshData[] pending = this.pending;
        if (pending == null) {
            return;
        }
        boolean boundAny = false;
        for (int i = 0; i < this.buffers.length; i++) {
            if (i >= pending.length || pending[i] == null) {
                continue;
            }
            if (this.buffers[i] == null) {
                this.buffers[i] = new VertexBuffer(VertexBuffer.Usage.STATIC);
            }
            this.buffers[i].bind();
            // upload 内部会 close 掉 MeshData，这里直接把所有权交出去
            this.buffers[i].upload(pending[i]);
            pending[i] = null;
            boundAny = true;
        }
        if (boundAny) {
            // 交还给原版：不要把我们刚建好的 VAO 留在绑定状态，否则下一批 BufferBuilder
            // 顶点会写进这块静态网格的 VAO 里
            VertexBuffer.unbind();
        }
    }

    /** 是否还有分组已经没了 GL 对象（首次上传后为 false）。 */
    public boolean needsUpload() {
        if (this.pending == null) {
            return false;
        }
        for (MeshData data : this.pending) {
            if (data != null) {
                return true;
            }
        }
        return false;
    }

    /** 释放全部 GL 对象；调用方必须保证当前在渲染线程（或包在 recordRenderCall 里）。 */
    public void release() {
        if (this.buffers != null) {
            for (VertexBuffer buffer : this.buffers) {
                if (buffer != null) {
                    buffer.close();
                }
            }
            this.buffers = null;
            // 刚关掉的 VAO 有可能正是当前绑定的那块；留着绑定号就是野指针，必须先解绑
            VertexBuffer.unbind();
        }
        if (this.pending != null) {
            for (int i = 0; i < this.pending.length; i++) {
                if (this.pending[i] != null) {
                    this.pending[i].close();
                    this.pending[i] = null;
                }
            }
        }
        this.bytes = 0L;
        this.triangles = 0;
    }

    /**
     * 画第 {@code index} 个分组（仍保持调用方当前激活的 {@code RenderType} 状态）。
     * 失败（未上传 / GL 对象已失效）返回 {@code false}，由调用方降级到 CPU 路径。
     */
    public boolean drawGroup(int index, ShaderInstance shader, Matrix4f modelView, Matrix4f projection) {
        if (this.buffers == null || index < 0 || index >= this.buffers.length || this.buffers[index] == null) {
            return false;
        }
        VertexBuffer buffer = this.buffers[index];
        if (buffer.isInvalid()) {
            return false;
        }
        buffer.bind();
        buffer.drawWithShader(modelView, projection, shader);
        VertexBuffer.unbind();
        return true;
    }

    /** 供 {@link MeshBufferManager} 在上下文丢失后判定是否需要重新装箱。 */
    public boolean isLost() {
        if (this.buffers == null) {
            return this.pending == null;
        }
        for (VertexBuffer buffer : this.buffers) {
            if (buffer != null && buffer.isInvalid()) {
                return true;
            }
        }
        return false;
    }
}
