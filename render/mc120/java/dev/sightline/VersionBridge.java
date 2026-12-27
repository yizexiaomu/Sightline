package dev.sightline;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

final class VersionBridge {
    private VersionBridge() {}
    static boolean leashed(Entity entity) { return entity instanceof Mob mob && mob.isLeashed(); }

    private static final MethodHandle SHADOW = shadowAccessor();
    private static MethodHandle shadowAccessor() {
        try {
            Class<?> state = Class.forName("net.irisshaders.iris.shadows.ShadowRenderingState", false,
                    VersionBridge.class.getClassLoader());
            return MethodHandles.publicLookup().findStatic(state, "areShadowsCurrentlyBeingRendered",
                    MethodType.methodType(boolean.class));
        } catch (ReflectiveOperationException | LinkageError absent) {
            return null;
        }
    }
    static boolean shadowPass() {
        if (SHADOW==null) return false;
        try { return (boolean) SHADOW.invokeExact(); }
        catch (Throwable unavailable) { return true; }
    }
}
