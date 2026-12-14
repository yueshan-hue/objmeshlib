/**
 * 模型格式扩展层（对外稳定契约）。
 *
 * <p>本包回答「一种新文件格式如何接进库」这一件事：
 * <ul>
 *     <li>{@link net.objmeshlib.api.load.IModelParser}：按 id 判断能否处理并解析出网格，
 *         OBJ / bbmodel / geo.json / 原版 Java model 都实现它；新增格式只需再写一个实现
 *         并通过 {@code ObjMeshLib#registerParser} 注册，不改库核心。</li>
 *     <li>{@link net.objmeshlib.api.load.IModelProvider}：跳过文件格式，程序化直接产出网格。</li>
 *     <li>{@link net.objmeshlib.api.load.IModelContext} /
 *         {@link net.objmeshlib.api.load.IModelTextures}：解析期环境（资源读取、内嵌贴图登记）。</li>
 * </ul>
 *
 * <p>与 {@code net.objmeshlib.api} 其余部分一样，本包内的类型可以在编译期安全依赖；
 * {@code net.objmeshlib.internal} 下的实现随时可变，使用方不应引用。
 */
package net.objmeshlib.api.load;
