package dev.sightline;

/** Verified iterationRP deferred stages. Shader sources are modified only during include loading. */
final class SurfaceLight {
    static final String WARP="84cf4bfab61aeee21b7b8bead047620f26affd933d83d0782831f826a99ca5b7";
    static final String SOLID="5ed871f15b91ddf655daed2f05c0e10fd9dba0bae6901b44313245b86c022ee7";
    static final String HISTORY="5bad05ee061e3132146bff5424388510a9390a6267d52b81c362db155b96cc4e";
    static final String MATERIAL_KEY="sightlineMaterials137";
    static final String HISTORY_KEY="sightlineHistory137";
    private SurfaceLight() {}

    // Both consumers need exactly the same decoded normals and curved lightmap.
    // Identical packed normals need only one octahedral decode. The path tracer
    // never uses the material, parallax or albedo fields of the solid G-buffer.
    private static final String NORMALS="""
            vec4 slPacked137=texelFetch(colortex5,texelCoord,0);
            vec4 slNormals137=texelFetch(colortex6,texelCoord,0);
            gbuffer.worldNormal=DecodeNormal(slNormals137.xy);
            gbuffer.vertexNormal=slNormals137.xy==slNormals137.zw ? gbuffer.worldNormal : DecodeNormal(slNormals137.zw);
            gbuffer.lightmap=Unpack2xU8_from_U16(slPacked137.w);
            #ifdef DIMENSION_END
            gbuffer.lightmap.g=1.0;
            #else
            gbuffer.lightmap.g=SkyLightmapCurve(gbuffer.lightmap.g);
            #endif
            """;

    private static String decode(String key,boolean solid) {
        String fields=solid ? """
            gbuffer.albedo=GammaToLinear(texelFetch(colortex0,texelCoord,0).rgb);
            gbuffer.albedoAlpha=1.0;
            uint slMaterial137=uint(slPacked137.b*65535.0);
            gbuffer.materialID=float(slMaterial137 & 127u);
            gbuffer.parallaxShadow=float(slMaterial137 >> 8u)/255.0;
            gbuffer.material=MaterialFromTex(vec4(Unpack2xU8_from_U16(slPacked137.x),Unpack2xU8_from_U16(slPacked137.y)));
            """ : "";
        return "GbufferData gbuffer;\nif ("+key+") {\n"+NORMALS+fields+"\n} else { gbuffer=GetGbufferDataSoild(); }\n";
    }

    static void diffuse(String[] a,String key) {
        a[11]+="\nuniform bool "+key+";";
        a[44]="#define SIGHTLINE_WARP_READ137 "+key+"\n"+a[44];
        a[599]=decode(key,false);
        // Exact disjunction. Only normalize the ray when its first predicate
        // cannot accept the hit. No random numbers or visibility taps change.
        a[199]="if ("+key+") {\n"
                +"if (sh && saturate(distDiff) != distDiff) sh=dot(normalize(posDiff),viewRayDir)>0.99;\n"
                +"} else {\n"+a[199]+"\n}";
    }

    static String solid(String[] a) {
        a[167]="uniform bool "+MATERIAL_KEY+";\n#define SIGHTLINE_WARP_READ137 "+MATERIAL_KEY+"\n"+a[167];
        a[500]=decode(MATERIAL_KEY,true);
        // A fully opaque voxel shadow annihilates both downstream terms.
        // Keep all metal image stores and general surface output outside.
        a[646]+="\nif (!"+MATERIAL_KEY+" || any(notEqual(shadow,vec3(0.0)))) {";
        a[708]+="\n}";
        return String.join("\n",a);
    }

    // The RTWSM texture consists of two rows. A gather centered on their
    // shared horizontal edge returns both pairs of neighboring coefficients.
    // Keep the pack's full-precision mix instead of hardware interpolation.
    // Only the two verified deferred stages above define this macro.
    static String warp(String[] a) {
        a[10]+="""

            #ifdef SIGHTLINE_WARP_READ137
            if (SIGHTLINE_WARP_READ137 && textureSize(rtwWarp1D,0)==ivec2(RTW_RESOLUTION,2)) {
                vec2 slU137=(vec2(texel)+1.0)/float(RTW_RESOLUTION);
                vec4 slRowX137=textureGather(rtwWarp1D,vec2(slU137.x,0.5),0);
                vec4 slRowY137=textureGather(rtwWarp1D,vec2(slU137.y,0.5),0);
                float slWarpX137=mix(slRowX137.w,slRowX137.z,f.x);
                float slWarpY137=mix(slRowY137.x,slRowY137.y,f.y);
                return vec2(slWarpX137*2.0-1.0,slWarpY137*2.0-1.0);
            }
            #endif
            """;
        return String.join("\n",a);
    }

    static String history(String[] a) {
        a[0]+="\nuniform bool "+HISTORY_KEY+";";
        // The original loop visits 00, 10, 01, 11. The GLSL gather order is
        // 01, 11, 10, 00, so reorder each component once, keeping tap weights,
        // arithmetic and accumulation order unchanged. Different-sized
        // histories and the outermost reprojection border use native fetches.
        a[94]+="""

            ivec2 slSize137=textureSize(prevDepth2D,0);
            bool slRead137=sightlineHistory137 && slSize137==textureSize(colortex9,0)
                && all(lessThanEqual(slSize137,ivec2(32768)))
                && all(greaterThanEqual(prevTexel,vec2(0.0)))
                && all(lessThan(prevTexel,vec2(slSize137-ivec2(1))));
            vec4 slDepth137, slX137, slY137;
            if (slRead137) {
                vec2 slUV137=(prevTexel+1.0)/vec2(slSize137);
                slDepth137=textureGather(prevDepth2D,slUV137,0).wzxy;
                slX137=textureGather(colortex9,slUV137,0).wzxy;
                slY137=textureGather(colortex9,slUV137,1).wzxy;
            }
            """;
        a[103]=a[103].replace("= texelFetch","= slRead137 ? slDepth137[i] : texelFetch");
        a[136]="""
            vec2 slTap137=slRead137 ? vec2(slX137[i],slY137[i]) : texelFetch(colortex9,sampleTexel,0).xy;
            vec3 sampleNormal=slRead137 && slTap137==normalData.xy ? worldNormal : DecodeNormal(slTap137);
            """;
        return String.join("\n",a);
    }
}