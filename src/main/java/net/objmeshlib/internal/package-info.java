/**
 * ObjMeshLib 内部实现（非契约）。
 *
 * <p>本包（含 {@code obj} / {@code anim} / {@code load} / {@code bb} / {@code gpu} / {@code util} / {@code client}
 * 子包）里的任何类型都可能在不通知的情况下改名、合并或删除；使用方代码不应 import 它们。
 * 唯一的例外是 {@code ObjMeshLibMod} 入口类本身，它只是让模组被加载器接受。
 *
 * <h2>与 API 包的对应关系</h2>
 * <ul>
 *     <li>{@code obj.ObjParser} / {@code obj.MtlParser} —— 实现
 *         {@code api.mesh.ObjGeometry} 的构造（解析 + 三角化 + 顶点去重）。</li>
 *     <li>{@code load} —— 实现 {@code api.load.IModelParser} SPI 的内置格式解析器
 *         （OBJ / bbmodel / geo.json / 原版 JSON），按优先级链分派。</li>
 *     <li>{@code MeshManagerImpl} —— 实现 {@code api.ObjMeshManager}，同时充当
 *         原版重载监听器与 {@code api.render.ObjMeshRenderer.GpuBuffers}。</li>
 *     <li>{@code ServerNoopMeshManager} —— 专用服务端使用的 no-op 管理器，不触碰客户端类。</li>
 *     <li>{@code gpu} —— VBO 装箱 / 上传 / 释放，只允许在渲染线程调用。</li>
 *     <li>{@code anim.AnimationJsonLoader} —— 解析 {@code api.anim} 约定的自定义 JSON 格式。</li>
 * </ul>
 */
@ApiStatus.Internal
package net.objmeshlib.internal;

import org.jetbrains.annotations.ApiStatus;
