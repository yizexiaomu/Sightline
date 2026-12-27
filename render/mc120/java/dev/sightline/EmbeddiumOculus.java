package dev.sightline;

import me.jellysquid.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import me.jellysquid.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;

/** Optional Oculus 1.8.0 bridge. A known buffer layout alone says nothing
 * about vertex displacement by the user's shader. Only recognize Oculus's
 * built-in fallback terrain program and bypass any geometry or tessellation. */
final class EmbeddiumOculus {
    private static final String IRIS = "net.irisshaders.iris.";
    private static final String XHFP = IRIS + "compat.sodium.impl.vertex_format.terrain_xhfp.XHFPModelVertexType";
    private static final String DEFAULT_VERTEX = "8e4411e31d876de115a6467b8d59d2409da5c8a7a9f7b9a807f085679fd59fdb";

    private EmbeddiumOculus() {}

    // XHFPTerrainVertex.write stores x/y/z as three unsigned shorts at
    // offsets 0, 2, 4 with exactly the same decode as CompactChunkVertex.
    static boolean isExtended(ChunkVertexType type, int stride) {
        return EmbeddiumSections.OCULUS && stride == 40 && type.getClass().getName().equals(XHFP)
                && type.getPositionScale() == 1.0f / 2048.0f && type.getPositionOffset() == -8.0f;
    }

    private static final class Access {
        final MethodHandle pipeline, frustumOff, occlusionOff, terrain, shadow;
        final MethodHandle[][] stages = new MethodHandle[3][4];
        final String[] lastVertex = new String[3];
        final boolean[] trusted = new boolean[3];
        final long[] checked={-1,-1,-1};
        java.lang.ref.WeakReference<Object> checkedTerrain=new java.lang.ref.WeakReference<>(null);

        Access() throws ReflectiveOperationException {
            ClassLoader loader = EmbeddiumOculus.class.getClassLoader();
            Class<?> iris = Class.forName(IRIS + "Iris", false, loader);
            Class<?> manager = Class.forName(IRIS + "pipeline.PipelineManager", false, loader);
            Class<?> world = Class.forName(IRIS + "pipeline.WorldRenderingPipeline", false, loader);
            Class<?> sodium = Class.forName(IRIS + "pipeline.SodiumTerrainPipeline", false, loader);
            Class<?> shadows = Class.forName(IRIS + "shadows.ShadowRenderingState", false, loader);
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            pipeline = MethodHandles.filterReturnValue(
                    lookup.findStatic(iris, "getPipelineManager", MethodType.methodType(manager)),
                    lookup.findVirtual(manager, "getPipelineNullable", MethodType.methodType(world)));
            shadow = lookup.findStatic(shadows, "areShadowsCurrentlyBeingRendered", MethodType.methodType(boolean.class));
            terrain = lookup.findVirtual(world, "getSodiumTerrainPipeline", MethodType.methodType(sodium));
            frustumOff = lookup.findVirtual(world, "shouldDisableFrustumCulling", MethodType.methodType(boolean.class));
            occlusionOff = lookup.findVirtual(world, "shouldDisableOcclusionCulling", MethodType.methodType(boolean.class));
            String[] passes = {"TerrainSolid", "TerrainCutout", "Translucent"};
            String[] names = {"Vertex", "Geometry", "TessControl", "TessEval"};
            for (int p = 0; p < passes.length; p++)
                for (int s = 0; s < names.length; s++)
                    stages[p][s] = lookup.findVirtual(sodium, "get" + passes[p] + names[s] + "ShaderSource",
                            MethodType.methodType(Optional.class));
        }

        static Access open() {
            try { return new Access(); }
            catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) { return null; }
        }
    }

    // Lazy holder: chunk build workers only check the actual vertex type.
    private static class Render { static final Access API = Access.open(); }

    // 0 = unknown or shadow, 1 = explicit user distance only, 2 = normal.
    static int permission() {
        Access a = Render.API;
        if (a == null) return 0;
        try {
            if ((boolean)a.shadow.invokeExact()) return 0;
            Object world = a.pipeline.invoke();
            return world != null && ((boolean)a.frustumOff.invoke(world) || (boolean)a.occlusionOff.invoke(world)) ? 1 : 2;
        } catch (Throwable unavailable) { return 0; }
    }

    static boolean safeProgram(TerrainRenderPass pass) {
        Access a = Render.API;
        if (a == null) return false;
        try {
            Object world = a.pipeline.invoke();
            if (world == null) return false;
            Object terrain = a.terrain.invoke(world);
            if (terrain == null) return false;
            int p = pass == DefaultTerrainRenderPasses.SOLID ? 0 : pass == DefaultTerrainRenderPasses.CUTOUT ? 1 : 2;
            boolean reuse=Tune137.compat() && Visibility.terrainSnapshotValid();
            if (reuse && a.checkedTerrain.get()!=terrain) {
                java.util.Arrays.fill(a.checked,-1);
                a.checkedTerrain=new java.lang.ref.WeakReference<>(terrain);
            }
            if (reuse && a.checked[p]==Visibility.terrainFrame()) return a.trusted[p];
            MethodHandle[] stages = a.stages[p];
            for (int i = 1; i < stages.length; i++)
                if (((Optional<?>)stages[i].invoke(terrain)).isPresent()) return false;
            Object source = ((Optional<?>)stages[0].invoke(terrain)).orElse(null);
            if (!(source instanceof String vertex)) return false;
            if (a.lastVertex[p] != vertex) {
                byte[] hash = MessageDigest.getInstance("SHA-256").digest(vertex.getBytes(StandardCharsets.UTF_8));
                a.trusted[p] = DEFAULT_VERTEX.equals(HexFormat.of().formatHex(hash));
                a.lastVertex[p] = vertex;
            }
            if (reuse) a.checked[p]=Visibility.terrainFrame();
            return a.trusted[p];
        } catch (Throwable unavailable) { return false; }
    }
}
