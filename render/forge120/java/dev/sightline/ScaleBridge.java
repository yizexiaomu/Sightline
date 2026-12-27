package dev.sightline;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Optional bridge to the tested Super Resolution build. No direct dependency at startup. */
public final class ScaleBridge {
    private ScaleBridge() {}
    private static MethodHandle mode;
    private static Runnable resize;
    private static boolean attempted;
    private static boolean unavailable;
    private static float lastOriginal = 1f, lastActual = 1f;
    private static long changes;

    private static boolean bind() {
        if (attempted) return !unavailable;
        attempted = true;
        try {
            ClassLoader loader = ScaleBridge.class.getClassLoader();
            Class<?> config = Class.forName("io.homo.superresolution.common.config.SuperResolutionConfig", false, loader);
            Class<?> modes = Class.forName("io.homo.superresolution.common.workmode.SRWorkModeManager", false, loader);
            mode = MethodHandles.publicLookup().findStatic(modes,"isCurrentMode",
                    MethodType.methodType(boolean.class,String.class));
            resize = (Runnable)config.getField("resolutionChangeCallback").get(null);
            unavailable = resize == null;
        } catch (LinkageError | ReflectiveOperationException | RuntimeException unsupported) {
            unavailable = true;
        }
        return !unavailable;
    }

    // Only cap the regular 3D render target. Never override an inactive upscaler,
    // shader-provided scaling macros, a lower existing resolution, or the HUD.
    public static float apply(float original) {
        if (!(original>0f && original<1f) || !bind()) return original;
        try {
            if (!(boolean)mode.invokeExact("hack")) return original;
        } catch (Throwable unsupported) {
            unavailable = true;
            return original;
        }
        if (Settings.scaleChanged == null) Settings.scaleChanged = resize;
        float actual = Math.min(original, Settings.worldScale);
        if (actual != lastActual) changes++;
        lastOriginal = original;
        lastActual = actual;
        return actual;
    }
    public static String diagnostics() {
        return "originalScale="+lastOriginal+" actualScale="+lastActual+" scaleChanges="+changes
                +" srReady="+(Settings.scaleChanged!=null);
    }
}
