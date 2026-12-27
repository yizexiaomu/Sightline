package dev.sightline;

import com.mojang.blaze3d.vertex.VertexFormat;

/** Implemented by the mixin on the GPU buffer, not by the temporary upload data. */
public interface FaceSource {
    int[] sightline$boxes();
    VertexFormat.IndexType sightline$indexType();
}
