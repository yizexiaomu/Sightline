package dev.sightline;

import java.util.List;
import java.util.Set;
import net.minecraftforge.fml.loading.LoadingModList;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Optional internal renderer hooks must match the actual implementation version. */
public final class RendererPlugin implements IMixinConfigPlugin {
    private static boolean matches(String id, String version) {
        try {
            var list=LoadingModList.get();
            if (list==null) return false;
            for (var info:list.getMods()) {
                if (id.equals(info.getModId())) return version.equals(info.getVersion().toString());
            }
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
        return false;
    }
    public boolean shouldApplyMixin(String target, String name) {
        String simple = name.substring(name.lastIndexOf('.')+1);
        if (simple.startsWith("ChestFast")) return matches("embeddium","0.3.31+mc1.20.1") && matches("oculus","1.8.0");
        if (simple.startsWith("ShaderOpt") || simple.startsWith("WallShadow") || simple.startsWith("WallCaster")) return matches("oculus","1.8.0");
        if (simple.startsWith("SuperResolution")) return matches("super_resolution","0.9.0-alpha.1+dev.efd1e28.opengl");
        if (simple.startsWith("Embeddium") || simple.startsWith("FastBlock")) return matches("embeddium","0.3.31+mc1.20.1");
        if (simple.startsWith("Colorwheel")) return matches("colorwheel","1.2.1+mc1.20.1")
                && matches("flywheel","1.0.5") && matches("create","6.0.8");
        if (simple.startsWith("Flywheel") || simple.startsWith("Contraption") || simple.startsWith("EarlyVisual"))
            return matches("flywheel","1.0.5") && matches("create","6.0.8");
        return true;
    }
    public void onLoad(String pkg) {}
    public String getRefMapperConfig() { return null; }
    public void acceptTargets(Set<String> mine, Set<String> others) {}
    public List<String> getMixins() { return null; }
    public void preApply(String target, ClassNode node, String name, IMixinInfo info) {}
    public void postApply(String target, ClassNode node, String name, IMixinInfo info) {}
}
