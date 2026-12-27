package dev.sightline;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicInteger;

/** Specialize the two 3x3 upsample loops of the verified SR FSR2 v233 header. */
public final class FsrAccumulate137 {
    private FsrAccumulate137() {}
    private static final String PATH="shader/fsr2v233/include/ffx_fsr2_upsample.h";
    private static final String SHA="8c51585df573d58efb4213e693f1ae453b3103d50680e092db65e10e7da60549";
    private static final AtomicInteger accepted=new AtomicInteger(),rejected=new AtomicInteger();

    public static String patch(String path,String source) {
        if (source==null || path==null || !(path.equals(PATH) || path.endsWith("/"+PATH))) return source;
        try {
            byte[] bytes=source.getBytes(StandardCharsets.UTF_8);
            if (bytes.length==21098 && SHA.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))) {
                String result=specialize(source);
                accepted.incrementAndGet();
                return result;
            }
        } catch (NoSuchAlgorithmException | IllegalArgumentException | IndexOutOfBoundsException ignored) {
            // Any missing marker or unsupported header must preserve the original shader.
        }
        rejected.incrementAndGet();
        return source;
    }

    private static int find(String source,int from,String token) {
        int i=source.indexOf(token,from);
        if (i<0) throw new IllegalArgumentException();
        return i;
    }

    private static String specialize(String s) {
        int function=find(s,0,"FfxFloat32x4 ComputeUpsampledColorAndWeight(");
        int begin=find(s,function,"\n{\n")+3;
        int array=find(s,begin,"#if FFX_FSR2_USE_XBOX_PAIRED_16BIT_MATH_OPTIMIZATIONS");
        int unjittered=find(s,array,"    FfxFloat32x2 fSrcUnjitteredPos");
        int topLeft=find(s,unjittered,"    FfxInt32x2 offsetTL;");
        int kernel=find(s,topLeft,"    FfxFloat32x4 fColorAndWeight =");
        int kernelEnd=find(s,kernel,"#if FFX_FSR2_USE_XBOX_PAIRED_16BIT_MATH_OPTIMIZATIONS");
        int weight=find(s,kernelEnd,"            FfxFloat32 fSampleWeight = fOnScreenFactor");
        int sampleEnd=find(s,weight,"\n        }\n    }\n#endif");
        int finish=find(s,sampleEnd,"    RectificationBoxComputeVarianceBoxData(clippingBox);");
        int end=find(s,finish,"\n}\n");
        String sample=s.substring(weight,sampleEnd);
        StringBuilder out=new StringBuilder(s.length()+14500);
        out.append(s,0,begin).append("#if !FFX_FSR2_USE_XBOX_PAIRED_16BIT_MATH_OPTIMIZATIONS\n")
                .append("    if (sightlineFsrFast137) {\n")
                .append(s,begin,array).append(s,unjittered,topLeft);
        // Per axis the old offsetTL + sampleColRow is exactly (-1,0,1)
        // or (1,0,-1). Do not change ClampLoad's original zero-offset behavior.
        out.append("    FfxInt32x2 slStep0 = FfxInt32x2(fSrcUnjitteredPos.x > fSrcOutputPos.x ? 1 : -1, fSrcUnjitteredPos.y > fSrcOutputPos.y ? 1 : -1);\n")
                .append("    FfxInt32x2 slStep1 = FfxInt32x2(0,0);\n")
                .append("    FfxInt32x2 slStep2 = -slStep0;\n");
        for(int i=0;i<3;i++) out.append("    FfxInt32x2 slPos").append(i).append(" = iSrcInputPos + slStep").append(i).append(";\n");
        for(int n=0;n<9;n++){
            int x=n%3,y=n/3;
            out.append("    FfxFloat32x3 slTap").append(n).append(" = LoadPreparedInputColor(ClampLoad(FfxInt32x2(slPos")
                    .append(x).append(".x,slPos").append(y).append(".y),FfxInt32x2(0,0),FfxInt32x2(RenderSize())));\n");
        }
        out.append(s,kernel,kernelEnd);
        for(int i=0;i<3;i++){
            out.append("    FfxFloat32x2 slOffset").append(i).append(" = fBaseSampleOffset + FfxFloat32x2(slStep").append(i).append(");\n");
            out.append("    bvec2 slValid").append(i).append(" = lessThan(FfxUInt32x2(slPos").append(i).append("),FfxUInt32x2(RenderSize()));\n");
        }
        // Reuse the source arithmetic verbatim. Each tap retains its original
        // row-major position in the color and rectification reductions.
        for(int n=0;n<9;n++){
            int x=n%3,y=n/3;
            out.append("        {\n            FfxFloat32x2 fSrcSampleOffset = FfxFloat32x2(slOffset")
                    .append(x).append(".x,slOffset").append(y).append(".y);\n")
                    .append("            const FfxFloat32 fOnScreenFactor = FfxFloat32(slValid").append(x)
                    .append(".x && slValid").append(y).append(".y);\n")
                    .append(sample.replace("fSamples[iSampleIndex]","slTap"+n).replace("(row == 0) && (col == 0)",n==0?"true":"false"))
                    .append("\n        }\n");
        }
        out.append(s,finish,end).append("\n    } else\n#endif\n    {\n")
                .append(s,begin,end).append("\n    }").append(s,end,s.length());
        return out.toString();
    }

    public static String diagnostics() {
        return "fsrUpsamplePatched="+accepted.get()+" fsrUpsampleRejected="+rejected.get();
    }
}
