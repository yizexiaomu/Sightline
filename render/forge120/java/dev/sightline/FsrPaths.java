package dev.sightline;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import static org.lwjgl.opengl.GL43C.*;

/** Source-locked OpenGL FSR2 v2.3.3 specialization. Never change scale, camera motion or precision. */
public final class FsrPaths {
    static final boolean CLIP=!"false".equalsIgnoreCase(System.getProperty("sightline.fsrClip"));
    static final boolean ACCUM=!"false".equalsIgnoreCase(System.getProperty("sightline.fsrAccum"));
    static final boolean NEAREST=!"false".equalsIgnoreCase(System.getProperty("sightline.fsrNearest"));
    static final boolean SINGLE=!"false".equalsIgnoreCase(System.getProperty("sightline.fsrSingle"));
    private static final String COMMON="4a1c59b6a1ea834b5e4ac1d409e036510e3b26dd488143231585dcfddea099dc";
    private static final String RECON="25b0bfbde4db185c1c3ca4618a8ddac34045092875e4e8b7ecb822f224c8e647";
    private static final String RECON_H="3e6b31513aa17cc2ecd69b73506d508718e16f7a1dd32785dd616236590aa381";
    private static final String PREFIX="/shader/fsr2v233/";
    private static final String MAIN="ba61b69867cd42504ff0e34ea58a818104015c78c9fc5616ce0fc7695920cfa1";
    private static final String UPSCALE="7b66737ba6658de21e1df4fd1c9404e8c32f787259a77c4add6c5872cc7ef18c";
    private static final String DEPTH="ccb94e3fa01569480e73b1d3b9da641b6f843822bd43ddcac0f16de1bd064870";
    private static final String CALLBACK="f04ecb2c0db39d4b75d3ed5e1169549c44cbaa6fc3e77d561e02d21725e3b194";
    private static final int LOCATION=73;
    private static final String FLAG="sightlineFsrFast137";
    private static final String DECL="layout(location = "+LOCATION+") uniform bool "+FLAG+";\n";
    private static final Map<Integer,Integer> programs=new HashMap<>();
    private static volatile int patched,matched,rejected;
    private static long enabled,original;
    private static int last=-1;
    private FsrPaths(){}
    static String hash(String s)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.stripTrailing().getBytes(StandardCharsets.UTF_8)));
    }
    static String load(Class<?> owner,String shortName)throws Exception {
        try (InputStream is=owner.getResourceAsStream(PREFIX+"include/"+shortName)) {
            if (is==null) throw new java.io.IOException("missing FSR2 header");
            return new String(is.readAllBytes(),StandardCharsets.UTF_8).replace("\r","");
        }
    }
    public static String patch(Class<?> owner,String path,String text) {
        if ((!CLIP && !ACCUM && !NEAREST) || path==null || text==null || !path.startsWith(PREFIX))return text;
        boolean clip=CLIP && path.equals(PREFIX+"ffx_fsr2_depth_clip_pass.glsl");
        boolean accum=ACCUM && path.equals(PREFIX+"ffx_fsr2_accumulate_pass.glsl");
        boolean nearest=NEAREST && path.equals(PREFIX+"ffx_fsr2_reconstruct_previous_depth_pass.glsl");
        if (!clip && !accum && !nearest)return text;
        try {
            String src=text.replace("\r","");
            if (!(clip?MAIN:nearest?RECON:UPSCALE).equals(hash(src)) || !CALLBACK.equals(hash(load(owner,"ffx_fsr2_callbacks_glsl.h")))) {
                rejected++;return text;
            }
            if (!COMMON.equals(hash(load(owner,"ffx_fsr2_common.h")))) {rejected++;return text;}
            String file="ffx_fsr2_"+(clip?"depth_clip":nearest?"reconstruct_dilated_velocity_and_previous_depth":"upsample")+".h";
            String at="#include \"fsr2v233/include/"+file+"\"";
            if (!src.contains(at)) return text;
            String source=load(owner,file);
            String changed=clip ? clip(source) : nearest ? nearest(source) : FsrAccumulate137.patch(PREFIX+"include/"+file,source);
            if (source==changed) { rejected++;return text; }
            patched++;
            return src.replace(at,DECL+changed+"\n");
        } catch (Exception | LinkageError e) {rejected++;return text;}
    }
    static String nearest(String src)throws Exception {
        if (!RECON_H.equals(hash(src)))return src;
        String[] a=src.split("\n",-1);
        StringBuilder fast=new StringBuilder("""
            if (sightlineFsrFast137 && all(greaterThan(iPxPos,ivec2(0)))
                && all(lessThan(iPxPos,iPxSize-ivec2(1)))) {
                ivec2 slSize=textureSize(r_input_depth,0);
                if (all(lessThanEqual(iPxSize,slSize)) && all(lessThanEqual(slSize,ivec2(32768)))) {
                    vec4 slA=textureGather(r_input_depth,vec2(iPxPos)/vec2(slSize),0);
                    vec4 slB=textureGather(r_input_depth,vec2(iPxPos+ivec2(1,0))/vec2(slSize),0);
                    vec4 slC=textureGather(r_input_depth,vec2(iPxPos+ivec2(0,1))/vec2(slSize),0);
                    vec4 slD=textureGather(r_input_depth,vec2(iPxPos+ivec2(1,1))/vec2(slSize),0);
                    fNearestDepth=slA.y;
                    fNearestDepthCoord=iPxPos;
                    #if FFX_FSR2_OPTION_INVERTED_DEPTH
                    #define SL_CLOSER137(v) (v > fNearestDepth)
                    #else
                    #define SL_CLOSER137(v) (v < fNearestDepth)
                    #endif
                """);
        // Keep the center first, and the exact original tie-breaking order.
        String[] taps={"slB.y","slC.y","slA.z","slA.x","slC.x","slD.y","slA.w","slB.z"};
        for(int k=0;k<taps.length;k++)
            fast.append("if(SL_CLOSER137(").append(taps[k]).append(")){ fNearestDepth=").append(taps[k])
                .append("; fNearestDepthCoord=iPxPos+iSampleOffsets[").append(k+1).append("]; }\n");
        fast.append("#undef SL_CLOSER137\nreturn;\n}\n}\n");
        a[67]=fast.toString()+a[67];
        if (SINGLE) a[32]="""
            // At most 0.003 axis error leaves the center weight above
            // 0.994 and every other weight below the native 0.01 cutoff.
            if (sightlineFsrFast137 && IsOnScreen(iPxPos, iPxDepthSize)
                    && all(lessThan(abs((fReprojectedUv*RenderSize()-vec2(0.5))-vec2(iPxPos)),vec2(0.003)))) {
                StoreReconstructedDepth(iPxPos, fDepth);
                return;
            }
            """+a[32];
        return String.join("\n",a);
    }
    static String clip(String src)throws Exception {
        if (!DEPTH.equals(hash(src)))return src;
        String[] a=src.split("\n",-1);
        if (SINGLE) a[241]="""
            // Identical device depth gives zero view-space difference for the
            // only accepted tap. EvaluateSurface is then multiplied by zero.
            FfxFloat32 fDepthClip;
            if (sightlineFsrFast137 && IsOnScreen(iPxPos, RenderSize())
                    && all(lessThan(abs((fDilatedUv*RenderSize()-vec2(0.5))-vec2(iPxPos)),vec2(0.003)))
                    && LoadReconstructedPrevDepth(iPxPos)==fDilatedDepth) {
                fDepthClip=0.0;
            } else {
            """+a[241].replace("FfxFloat32 fDepthClip","fDepthClip")+"\n}";
        // Motion of one pixel or less always gives zero temporal divergence.
        // For valid device depth, the max/min depth divergence is nonnegative.
        // Do not touch motion-vector divergence or the output mask in this case.
        a[253]=""" 
            FfxFloat32 fTemporalMotionDifference;
            if (sightlineFsrFast137 && length(LoadDilatedMotionVector(iPxPos)*DisplaySize()) <= 1.0f) {
                fTemporalMotionDifference = 0.0f;
            } else {
            """+a[253].replace("FfxFloat32 fTemporalMotionDifference","fTemporalMotionDifference")+"\n}";
        // SR binds the same neutral one-texel R8 image to both optional
        // mask slots when no data was supplied. Its zero masks never enter
        // the color-weight loop. Any other texture retains every native tap.
        a[149]+="""

            if (sightlineFsrFast137
                && textureSize(r_reactive_mask,0) == ivec2(1)
                && textureSize(r_transparency_and_composition_mask,0) == ivec2(1)
                && texelFetch(r_reactive_mask,ivec2(0),0).r == 0.0
                && texelFetch(r_transparency_and_composition_mask,ivec2(0),0).r == 0.0) {
                StoreDilatedReactiveMasks(iPxLrPos, FfxFloat32x2(0.0f, fMotionDivergence));
                return;
            }
            """;
        return String.join("\n",a);
    }
    public static void linked(Object shader,int handle) {
        if ((!CLIP && !ACCUM && !NEAREST) || patched==0 || handle<=0)return;
        try {
            Object desc=shader.getClass().getMethod("getDescription").invoke(shader);
            String name=String.valueOf(desc.getClass().getMethod("shaderName").invoke(desc));
            int kind=name.equals("fsr2_depth_clip_v233")?1:name.equals("fsr2_accumulate_v233")?2:name.equals("fsr2_reconstruct_previous_depth_v233")?3:0;
            if (kind==0)return;
            Map<?,?> map=(Map<?,?>)desc.getClass().getMethod("sourceMap").invoke(desc);
            boolean ours=false;
            for (Object s:map.values()) if(s!=null && String.valueOf(s.getClass().getMethod("getSource").invoke(s)).contains(DECL)) ours=true;
            if (!ours || glGetProgrami(handle,GL_LINK_STATUS)==0) return;
            // SPIR-V program binaries need not expose uniform names. Verify
            // both location and type before issuing any glProgramUniform call.
            int n=glGetProgramInterfacei(handle,GL_UNIFORM,GL_ACTIVE_RESOURCES);
            int[] props={GL_LOCATION,GL_TYPE,GL_ARRAY_SIZE,GL_BLOCK_INDEX}, result=new int[4];
            for (int i=0;i<n;i++){
                glGetProgramResourceiv(handle,GL_UNIFORM,i,props,null,result);
                if (result[0]==LOCATION && result[1]==GL_BOOL && result[2]==1 && result[3]<0) {
                    programs.put(handle,kind);matched++;last=-1;return;
                }
            }
            rejected++;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e){rejected++;}
    }
    public static void remove(int handle){if(CLIP || ACCUM || NEAREST)programs.remove(handle);}
    public static void use(){
        if ((!CLIP && !ACCUM && !NEAREST) || programs.isEmpty())return;
        int bit=Tune137.compat() && Settings.pipelineBoost ? 1 : 0;
        if (bit!=last) {
            for (int id:programs.keySet()) if(glIsProgram(id))glProgramUniform1i(id,LOCATION,bit);
            last=bit;
        }
        if(bit==1)enabled++;else original++;
    }
    public static String diagnostics(){
        return " fsrPatched137="+patched+" fsrMatched137="+matched+" fsrRejected137="+rejected
                +" fsrFast137="+enabled+" fsrOriginal137="+original;
    }
}
