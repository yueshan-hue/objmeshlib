package net.objmeshlib.internal;

import net.neoforged.fml.loading.FMLPaths;
import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Path;

/**
 * 侧安全的装配辅助（内部实现）。
 *
 * <p>本类只允许引用两侧都存在的类（NeoForge / 原版通用层），
 * 是「服务端零客户端类加载」约束的第一道防线：
 * {@code Minecraft} / {@code TextureManager} 等资源获取逻辑全部在
 * {@code internal.client.ClientBootstrap}，只被逻辑客户端路径触达。
 */
@ApiStatus.Internal
public final class Bootstrap {
    private Bootstrap() {
    }

    /**
     * 配置目录（{@code <游戏根>/config}）。走 FML 的侧安全入口，
     * 拿不到（例如 FML 尚未引导）时退回当前工作目录下的 {@code config}。
     */
    public static Path configDir() {
        try {
            return FMLPaths.CONFIGDIR.get();
        } catch (RuntimeException e) {
            return Path.of("config");
        }
    }
}
