package net.objmeshlib.tools;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import org.jetbrains.annotations.Nullable;

/**
 * 只读 PNG 头部拿尺寸与合法性。
 *
 * <p>刻意不用 {@code NativeImage}：那是渲染线程的原版解码路径，无头进程去碰它就把工具变成了
 * 「需要 GL 环境」，而这个工具存在的意义正是不开游戏。校验台只需要宽高与「是不是 PNG」，
 * 直接从 IHDR 读八个字节即可，判定口径也和 {@code BbTextureStore.put} 的签名检查一致。
 */
final class PngInfo {
    private final int width;
    private final int height;

    private PngInfo(int width, int height) {
        this.width = width;
        this.height = height;
    }

    static boolean looksLikePng(byte[] bytes) {
        return bytes != null && bytes.length >= 8
                && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G';
    }

    /** 读不到（非 PNG / 截断）返回 {@code null}，由调用方按「尺寸未知」处理。 */
    @Nullable
    static PngInfo of(byte[] bytes) {
        if (!looksLikePng(bytes) || bytes.length < 24) {
            return null;
        }
        // 签名 8 字节 + chunk 长度 4 字节 + "IHDR" 4 字节，之后才是宽高（大端）
        ByteBuffer buffer = ByteBuffer.wrap(bytes, 16, 8);
        int width = buffer.getInt();
        int height = buffer.getInt();
        if (width <= 0 || height <= 0 || width > 16384 || height > 16384) {
            return null;
        }
        return new PngInfo(width, height);
    }

    /** 资源包里的贴图；不存在或读失败返回 {@code null}。 */
    @Nullable
    static PngInfo of(HeadlessEnv env, ResourceLocation id) {
        Resource resource = env.resources().getResource(id).orElse(null);
        if (resource == null) {
            return null;
        }
        try (InputStream in = resource.open()) {
            return of(in.readAllBytes());
        } catch (IOException e) {
            return null;
        }
    }

    int width() {
        return this.width;
    }

    int height() {
        return this.height;
    }

    @Override
    public String toString() {
        return this.width + "x" + this.height;
    }
}
