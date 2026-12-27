package dev.sightline;

import java.lang.ref.WeakReference;
import java.nio.file.FileSystem;
import java.nio.file.Path;
import java.util.Set;
import org.joml.Vector3f;

/**
 * iterationRP projects camera-relative points through mat3, discarding the
 * regular Iris model-view translation. For this exact archive convert points
 * back to the cached camera's space before projection. Directions, normals,
 * voxel origins and the actual shadow writer must remain unchanged.
 */
public final class ShadowOffset {
    private static final String MATRIX="mat3(shadowModelView0, shadowModelView1, shadowModelView2) * ";
    public static final String KEY="sightlineShadowDelta135";
    private static final Set<String> SOURCES=Set.of("BasicFunctions/Sunlight_Shadow.glsl",
            "PathTracing/Tracer/TracingUtilities.glsl","Programs/Composite/Translucent_FS.glsl",
            "RTWSM/BackwardAnalysis.glsl","Uniform/ShadowTransforms.glsl");
    private static volatile WeakReference<FileSystem> archive=new WeakReference<>(null);
    private static volatile boolean verified;
    private static volatile int patched, warpPatched;
    static final String WARP_TAG="sightlineVerifiedRtw137";
    private static final Set<String> WARP_FILES=Set.of("BackwardAnalysis.glsl","BlurImportance.glsl",
            "CollapseImportance.glsl","BuildingWarp.glsl");
    // Only the non-rendering-mode branch of these four verified kernels
    // returns before the first texture fetch, atomic, shared write or barrier.
    // The new uniform defaults to false, so the original result is unchanged.
    private static String tagWarp(Path file,String source) {
        if (!source.contains("if (rtwDiscardRefresh) return;") || file.getFileName()==null
                || !WARP_FILES.contains(file.getFileName().toString())
                || !file.toString().replace('\\','/').contains("/Lib/RTWSM/")
                || !ShaderOpt.verifiedPack(file)) return source;
        int start=source.lastIndexOf("void main(){");
        if (start<0 || source.indexOf("if (rtwDiscardRefresh) return;",start)<0) return source;
        warpPatched++;
        return source.substring(0,start)+"uniform bool "+WARP_TAG+";\n"+
                source.substring(start).replace("if (rtwDiscardRefresh) return;",
                        "if (rtwDiscardRefresh || "+WARP_TAG+") return;");
    }
    private static long reads, shifted;
    private static boolean registered;
    static float x,y,z;
    private ShadowOffset() {}
    public static synchronized String patch(Path file,String source) {
        if (source==null || file==null) return source;
        source=tagWarp(file,source);
        if (!source.contains(MATRIX)) return source;
        String path=file.toString().replace('\\','/');
        int marker=path.lastIndexOf("/Lib/");
        if (marker<0 || !SOURCES.contains(path.substring(marker+5))) return source;
        if (archive.get()!=file.getFileSystem()) {
            archive=new WeakReference<>(file.getFileSystem());
            verified=ShaderOpt.verifiedPack(file);
            patched=0;
        }
        if (!verified) return source;
        String result=source.replace(MATRIX+"worldPos;",MATRIX+"(worldPos + "+KEY+");")
                .replace(MATRIX+"hitWorldPos.xyz;",MATRIX+"(hitWorldPos.xyz + "+KEY+");");
        if (result.equals(source)) return source;
        // Keep GLSL extension declarations ahead of all declarations in the file.
        int first=result.indexOf(MATRIX+"(");
        int start=result.lastIndexOf("\n",first);
        // These includes can be concatenated into one shader. Declare the uniform once.
        String decl="\n#ifndef SIGHTLINE_DELTA_135\n#define SIGHTLINE_DELTA_135\nuniform vec3 "+KEY+";\n#endif\n";
        int where=0;
        if (path.endsWith("/BackwardAnalysis.glsl")) {
            int last=result.lastIndexOf("#extension",first);
            if (last>=0) {
                int end=result.indexOf("#endif",last);
                if (end<0 || end>=start) return source;
                where=result.indexOf('\n',end);
                if (where<0) return source;
            }
        }
        patched++;
        return result.substring(0,where)+decl+result.substring(where);
    }
    public static void registered() { registered=true; }
    public static Vector3f delta() {
        reads++;
        if (x!=0 || y!=0 || z!=0) shifted++;
        return new Vector3f(x,y,z);
    }
    static boolean ready() { return registered && verified && patched>=3 && reads>0; }
    static void reset() { x=y=z=0; }
    public static String diagnostics() {
        return "offsetPatched="+patched+" offsetVerified="+verified+" offsetRegistered="+registered
                +" warpTagged="+warpPatched+" offsetReads="+reads+" offsetShift="+shifted;
    }
}