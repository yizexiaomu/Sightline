package dev.sightline;

import java.nio.file.Path;

/**
 * Additional specialization for iterationRP Alpha 0.8.9. Called only after
 * ScreenPrograms has verified the exact archive and filter source.
 */
public final class FilterKernel {
    private static final boolean EXPERIMENT=Boolean.getBoolean("sightline.filterPlane");
    private FilterKernel() {}

    public static String patch(Path file,String original,String edited) {
        if (!EXPERIMENT || original==edited || file==null || file.getFileName()==null
                || !"DiffuseSpatialFilter.glsl".equals(file.getFileName().toString())) return edited;
        return specialize(edited);
    }

    static String specialize(String input) {
        // Match the verified predecessor, including its fallback illumination path.
        int tap=input.indexOf("float slDirection137;");
        int fetch=input.indexOf("float sampleDepth = texelFetch(depthtex1, sampleTexel, 0).x;",tap);
        int end=input.indexOf("filteredData += sampleData * sampleWeight;",fetch);
        int dir=input.indexOf("float slCenter137 =");
        if (dir<0 || tap<dir || fetch<tap || end<fetch || input.indexOf("float slDirection137;",tap+1)>=0) return input;
        int afterFetch=input.indexOf('\n',fetch);
        if (afterFetch<fetch || afterFetch>=end) return input;

        // In this projection z is a scalar function of depth. The x and y
        // numerators and division order match the verified pack. No tap
        // changes its address or accumulation order. Exclude distant terrain
        // and the off switch, which both need the original mapping.
        String common=input.substring(tap,fetch)+input.substring(afterFetch,end);
        int init=common.indexOf("float sampleWeight =");
        if (init<0) return input;
        String fallback=common.substring(0,init)+common.substring(init+"float ".length());
        String plane="""
            float sampleWeight;
            #ifndef LOD_RENDERING
            if (sightlineFilter137 && sampleDepth == depth && sampleNormalData == normalData) {
                vec2 slCoord137 = (vec2(sampleTexel) + 0.5) * UNIFORM_PIXEL_SIZE;
                vec2 slNdc137 = slCoord137 * 2.0 - 1.0;
                vec2 slView137 = (vec2(gbufferProjectionInverse0.x, gbufferProjectionInverse0.y) *
                    slNdc137 + gbufferProjectionInverse1.xy) /
                    (gbufferProjectionInverse0.z * (depth * 2.0 - 1.0) + gbufferProjectionInverse0.w);
                float slGradient137 = dot(slView137-viewPos.xy,viewVertexNormal.xy);
                sampleWeight = step(abs(sampleDepth),0.999999);
                sampleWeight *= exp2(-abs(luminanceDiff) * varianceWeight);
                sampleWeight *= exp2(slCenter137 + depthWeight * abs(slGradient137));
            } else
            #endif
            {
            """;
        return input.substring(0,tap)+input.substring(fetch,afterFetch)+"\n"+plane+fallback+"\n}\n"+input.substring(end);
    }
}
