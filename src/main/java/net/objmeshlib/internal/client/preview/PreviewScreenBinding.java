package net.objmeshlib.internal.client.preview;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import org.jetbrains.annotations.ApiStatus;

/**
 * 游戏内预览操控界面的按键绑定（内部实现，dev 与生产包均挂）。
 *
 * <p>默认 {@code O} 键，可在「控制 → ObjMeshLib」里改键。只在世界内且当前没有其他界面时打开；
 * 面板打开后由 {@link PreviewScreen#keyPressed} 负责用同一按键或 {@code ESC} 收起，
 * 避免在输入框里打字时误关。
 */
@ApiStatus.Internal
public final class PreviewScreenBinding {
    public static final KeyMapping OPEN_KEY = new KeyMapping(
            "ObjMeshLib Preview", InputConstants.Type.KEYSYM, InputConstants.KEY_O, "ObjMeshLib");

    private PreviewScreenBinding() {
    }

    /** 模组总线 {@link RegisterKeyMappingsEvent}：登记到原版控制设置。 */
    public static void register(RegisterKeyMappingsEvent event) {
        event.register(OPEN_KEY);
    }

    /** 客户端 tick：把按键转成打开面板（只在主线程执行）。 */
    public static void onTick(ClientTickEvent.Post event) {
        boolean pressed = OPEN_KEY.consumeClick();
        if (!pressed) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.screen == null && mc.level != null && mc.player != null) {
            mc.setScreen(new PreviewScreen());
        }
    }
}
