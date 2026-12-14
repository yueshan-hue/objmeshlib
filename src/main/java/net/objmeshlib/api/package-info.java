/**
 * ObjMeshLib 对外 API（稳定契约）。
 *
 * <p>本包及其所有子包（{@code mesh} / {@code anim} / {@code render} / {@code debug} / {@code math} / {@code load}）
 * 是使用方唯一应该引用的包：类名、方法签名与语义都按兼容性维护。
 * 与之对应的实现细节放在 {@code net.objmeshlib.internal}，随时可变，使用方不得引用。
 *
 * <h2>入口</h2>
 * <ul>
 *     <li>{@link net.objmeshlib.api.ObjMeshLib} —— 唯一的 facade：拿管理器、拿调试存储、建实例。</li>
 *     <li>{@link net.objmeshlib.api.ObjMeshManager} —— 网格 / 动画资源的注册、缓存与显存管理。</li>
 *     <li>{@link net.objmeshlib.api.ObjInstance} —— 一份「正在显示」的模型（网格 + 动画状态 + 选项）。</li>
 * </ul>
 *
 * <h2>能力对应关系</h2>
 * <ol>
 *     <li>OBJ + MTL 解析：{@code api.mesh} 提供结果结构，解析器在内部包。</li>
 *     <li>格式扩展 SPI：{@code api.load}（{@code IModelParser} / {@code IModelProvider}），
 *         调用方注册模型或接入新格式都从这里入手。</li>
 *     <li>资源管理器：{@link net.objmeshlib.api.ObjMeshManager}。</li>
 *     <li>骨骼动画：{@code api.anim}。</li>
 *     <li>物品渲染辅助：{@code api.render}。</li>
 *     <li>调试接口：{@code api.debug}。</li>
 * </ol>
 *
 * <p>可空性：可能返回 {@code null} 的方法都显式标了
 * {@link org.jetbrains.annotations.Nullable}，未标注即表示非空。
 */
package net.objmeshlib.api;
