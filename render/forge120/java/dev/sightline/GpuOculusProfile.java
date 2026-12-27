package dev.sightline;

import net.irisshaders.iris.Iris;
import net.irisshaders.iris.shaderpack.ShaderPack;

/** Keep optional Iris types out of the vanilla path. Unknown projection transforms fail open. */
final class GpuOculusProfile {
    private GpuOculusProfile() {}

    static Object active() { return Iris.getCurrentPack().orElse(null); }

    static boolean compatible(Object pack) {
        if (!(pack instanceof ShaderPack shader) || !"iterationRP Alpha 0.8.9.zip".equals(Iris.getCurrentPackName()))
            return false;
        var values = shader.getShaderPackOptions().getOptionValues();
        // In-pack FSR renders into a sub-rectangle. External SR with a full-size render target is fine.
        return "-1".equals(values.getStringValue("FSR2_SCALE").orElse("-1"))
                && !values.getBooleanValue("CUSTOM_RENDER_RESOLUTION").orElse(false);
    }
}
