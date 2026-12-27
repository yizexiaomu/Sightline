package dev.sightline;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL42C;

/** Optional temporal indirect light for the exact, double-buffered iterationRP volume. */
public final class IndirectLight {
    private static final String FLAG="sightlineCarryIrradiance135";
    private static final String SPARSE="sightlineSparseIrradiance136";
    private static final String HASH="e56cea7a6fa2024d2f01280636542f9400537a97b4d71fe3c0ad3f0d86f5b844";
    private static volatile int matches;
    private static long computed, copies, skips, swaps, bytesSaved, sparseDispatches, parityCopies;
    private IndirectLight() {}
    public static String diagnostics() {
        return "indirectMatched="+matches+" indirectComputed="+computed+" indirectCopies="+copies+" indirectReuse="+skips
                +" indirectSwap="+swaps+" indirectBytesSaved="+bytesSaved+" indirectSparse="+sparseDispatches
                +" indirectParityCopies="+parityCopies;
    }

    public static String patch(Path p,String original) {
        if (p==null || p.getFileName()==null || original==null || !"IRC_CS.glsl".equals(p.getFileName().toString())) return original;
        try {
            String s=original.replace("\r","");
            if (!HASH.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)))) || !ShaderOpt.verifiedPack(p)) return original;
            int start=s.lastIndexOf("void main(){");
            if (start<0) return original;
            matches++;
            return s.substring(0,start)+"uniform bool "+FLAG+";\nuniform bool "+SPARSE+";\n"+SPARSE_HEAD
                    +"\nif ("+FLAG+") {\n"+"""
                ivec3 slPos = ivec3(gl_GlobalInvocationID.xyz);
                if ((frameCounter & 1) == 0)
                    imageStore(img_irradianceCache3D, slPos, texelFetch(irradianceCache3D_Alt, slPos, 0));
                else
                    imageStore(img_irradianceCache3D_Alt, slPos, texelFetch(irradianceCache3D, slPos, 0));
                return;
            }
            """+s.substring(start+"void main(){".length());
        } catch (Exception incompatible) { return original; }
    }

    // Each 16x8x1 workgroup contains two aligned 8x8x1 slices. A 0.91
    // marker certifies a complete 8^3 empty brick in this exact pack. Prove
    // the slice AND its six axial neighbors empty; never skip the particle
    // volume, which gets irradiance even without an adjacent block. Other
    // tiles run the original kernel with identical random seeds and samples.
    private static final String SPARSE_HEAD="""
            #ifdef PT_SPARE_TRACING
            shared uint slAir136[16];
            const ivec3 slOffset136[7] = ivec3[7](
                ivec3(0), ivec3(-1,0,0), ivec3(8,0,0), ivec3(0,-1,0),
                ivec3(0,8,0), ivec3(0,0,-1), ivec3(0,0,1));
            #endif
            void main(){
            #ifdef PT_SPARE_TRACING
                if (sightlineSparseIrradiance136) {
                    int slX = int(gl_LocalInvocationID.x);
                    int slGroup = slX & 8;
                    if (gl_LocalInvocationID.y == 0u) {
                        ivec3 slBase = ivec3(gl_WorkGroupID.xyz) * ivec3(16,8,1)
                                + ivec3(slGroup,0,0) + ((voxelResolutionInt - ircResolution) >> 1);
                        int slLane = slX & 7;
                        if (slLane == 7) {
                            ivec3 slMin = slBase - (voxelResolutionInt >> 1);
                            ivec3 slMax = slMin + ivec3(7,7,0);
                            bool slOutside = any(lessThan(slMax, ivec3(-32,-16,-32)))
                                    || any(greaterThan(slMin, ivec3(31,15,32)));
                            slAir136[slX] = uint(slOutside && all(greaterThanEqual(slBase, ivec3(0)))
                                    && all(lessThan(slBase + ivec3(7,7,0), voxelResolutionInt)));
                        } else {
                            ivec3 slProbe = clamp(slBase + slOffset136[slLane], ivec3(0), voxelResolutionInt - 1);
                            slAir136[slX] = uint(abs(texelFetch(voxelData3D, slProbe, 0).z - 0.91) < 0.00002);
                        }
                    }
                    barrier();
                    uint slEmpty = slAir136[slGroup] & slAir136[slGroup+1] & slAir136[slGroup+2]
                            & slAir136[slGroup+3] & slAir136[slGroup+4] & slAir136[slGroup+5]
                            & slAir136[slGroup+6] & slAir136[slGroup+7];
                    if (slEmpty != 0u) {
                        ivec3 slOut = ivec3(gl_GlobalInvocationID.xyz);
                        if ((frameCounter & 1) == 0) imageStore(img_irradianceCache3D, slOut, vec4(0.0));
                        else imageStore(img_irradianceCache3D_Alt, slOut, vec4(0.0));
                        return;
                    }
                }
            #endif
            """;

    public static final class Binding {
        private int flag=-2, sparse, imageA,imageB, counter, previousA,previousB,previousPhase, previousSize, uniform, sparseUniform;
        private long previous=-10;
        private boolean mirrored;
        public boolean skip(int program,int x,int y,int z) {
            if (flag==-1 || matches==0) return false;
            if (flag==-2) {
                flag=GL20C.glGetUniformLocation(program,FLAG);
                if (flag<0) return false;
                sparse=GL20C.glGetUniformLocation(program,SPARSE);
                imageA=GL20C.glGetUniformLocation(program,"img_irradianceCache3D");
                imageB=GL20C.glGetUniformLocation(program,"img_irradianceCache3D_Alt");
                counter=GL20C.glGetUniformLocation(program,"frameCounter");
                if (imageA<0 || imageB<0 || counter<0) { flag=-1;return false; }
            }
            boolean optimize=Settings.enabled && Settings.pipelineBoost
                    && (z==128 || z==192 || z==256) && x*16==z && y*8==z;
            boolean allow=optimize && Settings.lightReuse && Settings.wallBoost;
            int a=0,b=0,phase=0;
            if (allow || swapped) {
                int u=GL20C.glGetUniformi(program,imageA),v=GL20C.glGetUniformi(program,imageB);
                if (u>=0 && v>=0 && u!=v) {
                    a=GL30C.glGetIntegeri(GL42C.GL_IMAGE_BINDING_NAME,u);
                    b=GL30C.glGetIntegeri(GL42C.GL_IMAGE_BINDING_NAME,v);
                    phase=GL20C.glGetUniformi(program,counter)&1;
                }
            }
            long frame=Visibility.terrainFrame();
            boolean pair=a>0 && b>0 && a!=b && a==previousA && b==previousB && z==previousSize;
            if (swapped && pair && phase==previousPhase) {
                // An extra render or skipped frame can repeat the counter parity.
                // Restore the stale input slot before the normal shader reads it.
                WallShadow.repairLight(phase==0?a:b,phase==0?b:a,z);
                parityCopies++;
                bytesSaved-=(long)z*z*z*8L;
            }
            boolean same=allow && pair && phase!=previousPhase && previous+1==frame && WallShadow.replayingThisFrame();
            previous=frame; previousPhase=phase; previousA=allow?a:0; previousB=allow?b:0; previousSize=z;
            if (same && mirrored) { skips++; return true; }
            if (same && WallShadow.exchangeLight(a,b,z)) {
                // Only the first replay per refresh replaces a real copy.
                if (!swapped) bytesSaved+=(long)z*z*z*8L;
                swapped=true;
                previousA=b;
                previousB=a;
                swaps++;
                skips++;
                return true;
            }
            swapped=false;
            // A missing image hook retains the 1.3.5 copy-once path.
            mirrored=same;
            int value=same?1:0;
            if (value!=uniform) { GL41C.glProgramUniform1i(program,flag,value);uniform=value; }
            int empty=sparse>=0 && optimize && !same?1:0;
            if (empty!=sparseUniform) { GL41C.glProgramUniform1i(program,sparse,empty);sparseUniform=empty; }
            if (empty!=0) sparseDispatches++;
            if (same) copies++; else computed++;
            return false;
        }
        private boolean swapped;
    }
}
