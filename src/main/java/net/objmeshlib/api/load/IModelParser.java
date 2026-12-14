package net.objmeshlib.api.load;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.mesh.ObjGeometry;

/**
 * 模型格式解析器 SPI：一种文件格式 = 一个实现，新增格式不需要改库核心。
 *
 * <p>库自带四个实现（注册顺序即分派优先级，见 {@code net.objmeshlib.internal.load}）：
 * {@code .obj}（OBJ+MTL）、{@code .bbmodel}（Blockbench 工程）、{@code .geo.json}
 * （GeckoLib/Bedrock 几何）、原版 Java model {@code .json}（{@code elements} 数组）。
 *
 * <h2>分派规则</h2>
 * 管理器按 {@link #priority()} 降序（同优先级按注册顺序）取<b>第一个</b>
 * {@link #supports(ResourceLocation)} 为 {@code true} 的解析器处理该 id；
 * 选中后其 {@link #parse} 抛错即计入失败集合，<b>不会</b>回落到下一个解析器，
 * 以保证行为可预期。使用方自己的解析器想抢占内置格式，给一个更高的 priority 即可。
 *
 * <h2>线程与容错</h2>
 * {@link #parse} 在资源重载的 worker 线程调用，禁止触碰 GL；实现必须线程安全
 * （不持有跨调用可变状态，需要状态请每次 parse 新建局部对象）。
 * 格式错误请抛 {@code net.objmeshlib.api.ObjParseException}，IO 异常同样包装后抛出，
 * 库统一捕获降级，绝不允许异常逃逸导致游戏崩溃。
 */
public interface IModelParser {
    /** 高优先级抢先分派（内置解析器占 0～30，使用方建议 100+）。 */
    int PRIORITY_HIGH = 100;

    /**
     * 本解析器是否负责该 id。实现只应依据 id 本身判断（通常是路径后缀），
     * 不做文件内容读取；内容层面的误用在 {@link #parse} 里抛异常兜底。
     */
    boolean supports(ResourceLocation id);

    /**
     * 解析模型。
     *
     * @param id      注册时使用的资源 id，同时就是资源包内路径（{@code assets/<ns>/<path>}）
     * @param ctx     解析环境（资源读取、内嵌贴图登记）
     * @param options 解析选项；使用方未显式指定时管理器会改用 {@link #defaults()}
     * @return 不可变网格；文件确实存在但内容为空时也应返回空顶点网格而不是 {@code null}
     * @throws net.objmeshlib.api.ObjParseException 文件缺失、格式不符或内容损坏
     */
    ObjGeometry parse(ResourceLocation id, IModelContext ctx, ObjParseOptions options);

    /** 该格式的默认解析选项（单位约定、翻转开关等）。默认沿用 {@link ObjParseOptions#DEFAULT}。 */
    default ObjParseOptions defaults() {
        return ObjParseOptions.DEFAULT;
    }

    /**
     * 是否允许被目录批量扫描（{@code discover}）自动认领。
     * 后缀有歧义的格式（如原版 Java model 的 {@code .json} 与动画 / 其他 JSON 同后缀）
     * 应返回 {@code false}，要求使用方逐个 id 显式注册，避免批量扫描误报。
     */
    default boolean bulkDiscoverable() {
        return true;
    }

    /** 分派优先级，越大越先尝试；内置：bbmodel 30 / geo.json 20 / obj 10 / java json 0。 */
    default int priority() {
        return 0;
    }
}
