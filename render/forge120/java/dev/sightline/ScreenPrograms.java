package dev.sightline;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.joml.Vector3i;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL41C;

/** Source-checked optimizations for iterationRP's diffuse lighting, depth extrema and bloom atlas. */
public final class ScreenPrograms {
    private static final String FILTER="bb8c1156654bca9fa4302f7026ff59f4864e1d89e3441d2f1884e80754b8e1a8";
    private static final String BLOOM="28e8ce5278fd45dbc8bf2c404503b962ed1f8189b00ecd10d73522007183af86";
    private static final String TAA="547f23e4a9f94989983efa346e1cdb9ffd1633fae187d5f0bbb4c40299193427";
    private static final String MOTION="8f95372919cef1c363718e4fe3d2943ad32e2f65f1f9000f2b778705f7814b21";
    private static final String TRACE="9478c4a75472b0912b59ed98644f974f0595b78bf23c0e8a78f9a67e83baa5e5";
    private static final String TRACE_KEY="sightlineTraceRuns137";
    private static final boolean SURFACE=!"false".equalsIgnoreCase(System.getProperty("sightline.surfaceLight"));
    private static final boolean TRACE_ENABLED=!"false".equalsIgnoreCase(System.getProperty("sightline.traceRuns"));
    private static final String GATHER_KEY="sightlineGather137";
    private static final String LIGHT_KEY="sightlineFilter137", X_KEY="sightlineAtlasX137", Y_KEY="sightlineAtlasY137";
    private static volatile boolean filterSeen, bloomSeen, gatherSeen, traceSeen, materialSeen, historySeen;
    private static long filterUses, gatherUses, traceUses, materialUses, historyUses, horizontal, vertical, saved, full;
    private ScreenPrograms() {}

    static String diagnostics() {
        return " lightFilter137="+filterUses+" depthGather137="+gatherUses+" bloomHorizontal137="+horizontal+" bloomVertical137="+vertical
                +" bloomSavedGroups137="+saved+" bloomOriginalGroups137="+full+" traceRuns137="+traceUses
                +" surfaceLight137="+materialUses+" lightHistory137="+historyUses;
    }

    public static String patch(Path path,String source) {
        if (path==null || source==null || path.getFileName()==null) return source;
        String wanted=switch(path.getFileName().toString()) {
            case "DiffuseSpatialFilter.glsl" -> FILTER;
            case "Bloom_CS.glsl" -> BLOOM;
            case "TAA.glsl" -> TAA;
            case "DiffuseTracing_FS.glsl" -> SURFACE || TRACE_ENABLED ? TRACE : null;
            case "SampleWarp.glsl" -> SURFACE ? SurfaceLight.WARP : null;
            case "Soild_FS.glsl" -> SURFACE ? SurfaceLight.SOLID : null;
            case "DiffuseTemporalFilter.glsl" -> SURFACE ? SurfaceLight.HISTORY : null;
            case "MotionBlur_FS.glsl" -> MOTION;
            default -> null;
        };
        if (wanted==null) return source;
        try {
            String s=source.replace("\r","");
            if (!wanted.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)))) || !ShaderOpt.verifiedPack(path)) return source;
            if (wanted.equals(FILTER)) {
                String patched=filter(s.split("\n",-1));
                filterSeen=true;
                return patched;
            }
            if (wanted.equals(TRACE)) {
                String patched=trace(s.split("\n",-1));
                if (TRACE_ENABLED) traceSeen=true;
                else materialSeen=true;
                return patched;
            }
            if (wanted.equals(SurfaceLight.WARP)) return SurfaceLight.warp(s.split("\n",-1));
            if (wanted.equals(SurfaceLight.SOLID)) {
                String patched=SurfaceLight.solid(s.split("\n",-1));
                materialSeen=true;
                return patched;
            }
            if (wanted.equals(SurfaceLight.HISTORY)) {
                String patched=SurfaceLight.history(s.split("\n",-1));
                historySeen=true;
                return patched;
            }
            if (wanted.equals(TAA) || wanted.equals(MOTION)) {
                String patched=depth(s.split("\n",-1),wanted.equals(TAA));
                gatherSeen=true;
                return patched;
            }
            String patched=atlas(s.split("\n",-1));
            bloomSeen=true;
            return patched;
        } catch (Exception | LinkageError unavailable) { return source; }
    }

    // The center and all taps use the same normal decoder and lighting matrix.
    // Cache the center's exact normal term, including its original normalization
    // error. A different packed normal keeps the shader's original expression.
    // The edge can contribute only when both scalar gates are positive. Move its
    // length and vertex normal transform behind those gates. A tap with the
    // same vertex normal has dot(-posDiff,normal) == -depthGradient, so the
    // positive-gradient gate implies its opposite-sign step is zero.
    // All sample positions and tap accumulations remain unchanged.
    private static String filter(String[] a) {
        a[0]="uniform bool "+LIGHT_KEY+";\n"+a[0];
        int start=0;
        while (!a[start].contains("vec4 filteredData =")) start++;
        a[start]="float slCenter137 = "+LIGHT_KEY+" ? normalWeight * log2(saturate(dot(worldNormal,worldNormal))) : 0.0;\n"+a[start];
        String normal=a[113], vertex=a[114], length=a[130], edge=a[141], extent=a[142], gradient=a[143];
        a[113] = """
            float slDirection137;
            if (sightlineFilter137 && sampleNormalData.xy == normalData.xy) {
                slDirection137 = slCenter137;
            } else {
            """+normal+"\nslDirection137=normalWeight * log2(saturate(dot(sampleNormal,worldNormal)));\n}";
        a[114]=a[130]="";
        a[137]="slDirection137 +";
        a[141]="float edgeWeight = 0.0;\nif (!sightlineFilter137 || (luminanceDiff <= 0.0 && depthGradient * 25.0 > 1.0 && sampleNormalData.zw != normalData.zw)) {\n"
                +vertex+"\n"+length+"\n"+edge.replace("float edgeWeight","edgeWeight")+"\n"+extent+"\n"+gradient+"\n}";
        a[142]=a[143]="";
        return String.join("\n",a);
    }

    // Keep the complete empty-cell path in a compact inner loop. Above
    // 0.59 the pack's decoded ID is always >5999, so none of its light,
    // material or shape cases can run. Consume the original step budget
    // and check range before every fetch, including the last cell. Reuse
    // the exact source arithmetic to preserve tied faces and ray lengths.
    private static String trace(String[] a) {
        if (SURFACE) SurfaceLight.diffuse(a, TRACE_ENABLED ? TRACE_KEY : SurfaceLight.MATERIAL_KEY);
        else a[11]+="\nuniform bool "+TRACE_KEY+";";
        if (!TRACE_ENABLED) return String.join("\n",a);
        StringBuilder step=new StringBuilder();
        for (int j=413;j<=438;j++) step.append(a[j]).append('\n');
        String bound=a[340].substring(a[340].indexOf("rayLength >"),a[340].indexOf(") break;"));
        a[342]+="""

            #ifdef PT_SPARE_TRACING
            if (sightlineTraceRuns137) {
                bool slEnd137=false;
                while (voxelData.z > 0.59) {
                    %s
                    ++i;
                    if (i >= PT_DIFFUSE_TRACING_DISTANCE || %s) {
                        slEnd137=true;
                        break;
                    }
                    %s
                }
                if (slEnd137) break;
            }
            #endif
            """.formatted(step,bound,a[342].strip().substring("vec4 ".length()));
        return String.join("\n",a);
    }

    // The four overlapping 2x2 footprints contain exactly the same 3x3
    // depth neighborhood. Duplicates do not change its extrema. Gather at
    // texel corners for a half-texel safety margin. The original fetches
    // handle borders, unusual sizes and the Nether's packed depth format.
    private static String depth(String[] a,boolean taa) {
        a[12]+="\nuniform bool "+GATHER_KEY+";";
        if (taa) {
            a[207]+=gather("nearestTexel","colortex3",3);
            a[369]+=gather("coord","depthSampler",0);
        } else {
            a[48]+=gather("nearestTexel","depthSampler",0);
        }
        return String.join("\n",a);
    }

    private static String gather(String coord,String sampler,int channel) {
        String result=channel==3 ? """
                vec4 slHigh137=max(max(slA137,slB137),max(slC137,slD137));
                return vec2(1.0-max(max(slHigh137.x,slHigh137.y),max(slHigh137.z,slHigh137.w)),1.0-slMin137);
                """ : "return slMin137;";
        return """

            if (sightlineGather137) {
                ivec2 slSize137=textureSize(%1$s,0);
                if (all(greaterThan(%2$s,ivec2(0))) && all(lessThan(%2$s,slSize137-ivec2(1)))
                        && all(lessThanEqual(slSize137,ivec2(32768)))) {
                    vec2 slUV137=vec2(%2$s)/vec2(slSize137);
                    vec4 slA137=textureGatherOffset(%1$s,slUV137,ivec2(0,0),%3$s);
                    vec4 slB137=textureGatherOffset(%1$s,slUV137,ivec2(1,0),%3$s);
                    vec4 slC137=textureGatherOffset(%1$s,slUV137,ivec2(0,1),%3$s);
                    vec4 slD137=textureGatherOffset(%1$s,slUV137,ivec2(1,1),%3$s);
                    vec4 slLow137=min(min(slA137,slB137),min(slC137,slD137));
                    float slMin137=min(min(slLow137.x,slLow137.y),min(slLow137.z,slLow137.w));
                    %4$s
                }
            }
            """.formatted(sampler,coord,channel,result);
    }

    // Six rectangles share a packed atlas. For X, no texel beyond the rightmost
    // edge is written, so the dispatch may be shortened. For Y the exterior must
    // still be cleared. Classify the full 16x8 workgroup before entering the six
    // variable-radius filters. The Y path has no barrier after its early return.
    private static String atlas(String[] a) {
        a[171]+="\nuniform bool "+X_KEY+";";
        a[297]+="\nuniform bool "+Y_KEY+";";
        a[205]+="""

            if (sightlineAtlasX137 && float(gl_WorkGroupID.x * 16u) > screenSize.x * 0.24609375 + 24.0
                && abs(screenSize.x * pixelSize.x - 1.0) < 0.00001 && screenSize.x <= 32768.0) return;
            """;
        a[342]+="""

            if (sightlineAtlasY137 && all(lessThanEqual(screenSize, vec2(32768.0)))
                    && all(lessThan(abs(screenSize * pixelSize - 1.0), vec2(0.00001)))) {
                vec2 slTile137 = vec2(gl_WorkGroupID.xy * uvec2(16,8));
                // Each successive level halves its height. If the group's
                // lower-left corner is beyond every upper-right edge, no lane
                // can sample any level. Preserve the mandatory black write.
                if (slTile137.x > screenSize.x * 0.24609375 + 24.0
                    || (slTile137.x > screenSize.x * 0.125 + 9.0 && slTile137.y > screenSize.y * 0.0625 + 5.0)
                    || (slTile137.x > screenSize.x * 0.1875 + 12.0 && slTile137.y > screenSize.y * 0.03125 + 5.0)
                    || (slTile137.x > screenSize.x * 0.21875 + 15.0 && slTile137.y > screenSize.y * 0.015625 + 5.0)) {
                    imageStore(colorimg2, texelCoord, vec4(0.0));
                    return;
                }
            }
            """;
        return String.join("\n",a);
    }

    /** One binding per Oculus program. No object names or locations survive a reload. */
    public static final class Binding {
        private int location=-2, prior=-1, viewport=-1, reciprocal=-1;
        private boolean x, gather, trace, material, history;
        private final float[] dims=new float[2], pixel=new float[2];
        private final Vector3i cropped=new Vector3i();
        public void filter(int id) {
            if ((!filterSeen && !gatherSeen && !traceSeen && !materialSeen && !historySeen) || location==-1) return;
            if (location==-2) {
                location=filterSeen ? GL20C.glGetUniformLocation(id,LIGHT_KEY) : -1;
                if (location<0 && gatherSeen) {
                    location=GL20C.glGetUniformLocation(id,GATHER_KEY);
                    gather=location>=0;
                }
                if (location<0 && traceSeen) {
                    location=GL20C.glGetUniformLocation(id,TRACE_KEY);
                    trace=location>=0;
                }
                if (location<0 && materialSeen) {
                    location=GL20C.glGetUniformLocation(id,SurfaceLight.MATERIAL_KEY);
                    material=location>=0;
                }
                if (location<0 && historySeen) {
                    location=GL20C.glGetUniformLocation(id,SurfaceLight.HISTORY_KEY);
                    history=location>=0;
                }
            }
            if (location<0) return;
            boolean value=Settings.pipelineBoost && (gather ? Tune137.tiles() : Tune137.light());
            set(id,value);
            if (value) {
                if (gather) gatherUses++;
                else if (trace) {
                    traceUses++;
                    if (SURFACE) materialUses++;
                }
                else if (material) materialUses++;
                else if (history) historyUses++;
                else filterUses++;
            }
        }
        private void set(int id,boolean value) {
            int bit=value?1:0;
            if (bit!=prior) { GL41C.glProgramUniform1i(id,location,bit); prior=bit; }
        }
        public Vector3i atlas(int id,Vector3i work) {
            if (!bloomSeen || location==-1) return work;
            if (location==-2) {
                location=GL20C.glGetUniformLocation(id,X_KEY);
                x=location>=0;
                if (x) {
                    viewport=GL20C.glGetUniformLocation(id,"screenSize");
                    reciprocal=GL20C.glGetUniformLocation(id,"pixelSize");
                } else location=GL20C.glGetUniformLocation(id,Y_KEY);
            }
            if (location<0) return work;
            boolean value=Settings.pipelineBoost && Tune137.tiles();
            set(id,value);
            if (!value) return work;
            if (!x) { vertical++; return work; }
            horizontal++;
            if (work.z!=1 || work.x<=0 || work.y<=0 || viewport<0 || reciprocal<0) return work;
            GL20C.glGetUniformfv(id,viewport,dims);
            GL20C.glGetUniformfv(id,reciprocal,pixel);
            int limit=columns(dims[0],pixel[0],work.x);
            full+=(long)work.x*work.y;
            if (limit>=work.x) return work;
            saved+=(long)(work.x-limit)*work.y;
            return cropped.set(limit,work.y,work.z);
        }
    }

    static int columns(float w,float pixel,int groups) {
        if (!(w>=32 && w<=32768 && Math.abs(w*pixel-1)<0.00001f)) return groups;
        // The complete LOD3..8 footprint is 63/256 of the width plus six
        // 3-pixel gutters, a 1-pixel border and rounding. Reserve 24 pixels.
        return Math.min(groups,(int)Math.floor((w*(63.0/256)+24.0)/16.0)+1);
    }
}