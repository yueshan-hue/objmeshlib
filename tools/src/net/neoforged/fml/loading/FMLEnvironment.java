package net.neoforged.fml.loading;

/**
 * Headless shim. NOT part of the library, never shipped: this file lives under {@code tools/}
 * and is only compiled into {@code tools/out/classes}, which objtools.ps1 appends LAST on the
 * classpath so that a real {@code loader-<fml>.jar} wins whenever it is present.
 *
 * <p>Why it has to exist: the {@code net.minecraft} classes in {@code neoforge-*-merged.jar}
 * are NeoForge-patched, and {@code ResourceLocation}'s static initializer builds a translatable
 * Brigadier message. {@code TranslatableContents.<init>} then reads
 * {@code FMLEnvironment.production}, so touching ResourceLocation at all pulls in FML -- even
 * though this harness never loads a mod. The NeoForge artifact jars carry
 * {@code net.neoforged.neoforge} but no {@code net.neoforged.fml}, and on this machine the FML
 * binaries are absent from the dependency cache (only loader-4.0.45-sources.jar is there), so
 * without this shim the tool dies in the very first {@code ResourceLocation} call.
 *
 * <p>Declared surface is deliberately the one field the patched MC bytecode reads. The upstream
 * class also exposes {@code dist}, which is not declared here because {@code Dist} itself is
 * missing from the cache too; if some other code path needs it, that will show up as a
 * NoClassDefFoundError for {@code net/neoforged/api/distmarker/Dist}, not as silent misbehaviour.
 *
 * <p>{@code production = false} mirrors the dev-runtime value the real class computes
 * ({@code FMLLoader.isProduction()} is false under a dev launch target), so the assertion-style
 * argument checks in TranslatableContents stay active here as well.
 */
public final class FMLEnvironment {
    /** Read by patched {@code TranslatableContents} / {@code Style} to pick dev vs release strictness. */
    public static final boolean production = false;

    private FMLEnvironment() {
    }
}
