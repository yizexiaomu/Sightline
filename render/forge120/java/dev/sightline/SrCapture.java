package dev.sightline;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Eligibility for the optional efd1e28 OpenGL FSR2 -> Vulkan presentation path. */
public final class SrCapture {
    private SrCapture() {}
    private static boolean unavailable;
    private static Gate gate;
    private static long hudless,depth,motion,kept;

    // Bound only from the version-checked FrameResources mixin on the render thread.
    // No SR classes or native libraries are loaded by a diagnostics request.
    private static final class Gate {
        private static Class<?> type(String name) throws ClassNotFoundException {
            return Class.forName("io.homo.superresolution.common."+name,false,SrCapture.class.getClassLoader());
        }
        private static MethodHandle flag(Class<?> owner,String name) throws ReflectiveOperationException {
            return MethodHandles.publicLookup().findStatic(owner,name,MethodType.methodType(boolean.class));
        }
        private static MethodHandle value(Class<?> owner,String name) throws ReflectiveOperationException {
            return MethodHandles.publicLookup().unreflect(owner.getMethod(name))
                    .asType(MethodType.methodType(Object.class));
        }
        private final Class<?> fsr2;
        private final Object off;
        private final MethodHandle algorithm,configured,active,vulkan,imgui,debug,renderDoc,dataset;

        Gate() throws ReflectiveOperationException {
            Class<?> config=type("config.SuperResolutionConfig");
            fsr2=type("upscale.fsr2.FSR2");
            off=type("framegeneration.FrameGenerationMode").getField("OFF").get(null);
            algorithm=value(type("SuperResolution"),"getCurrentAlgorithm");
            configured=value(config,"getFrameGenerationMode");
            active=flag(type("framegeneration.FrameGeneration"),"isFrameGenerationEnabled");
            vulkan=flag(config,"isEnableVulkanPresentation");
            imgui=flag(config,"isEnableImgui");
            debug=flag(config,"isEnableDebug");
            renderDoc=flag(config,"isEnableRenderDoc");
            dataset=flag(config,"isEnableDatasetGenerator");
        }

        boolean unused() throws Throwable {
            Object current=(Object)algorithm.invokeExact();
            return current!=null && current.getClass()==fsr2 && (boolean)vulkan.invokeExact()
                    && off!=null && (Object)configured.invokeExact()==off && !(boolean)active.invokeExact()
                    && !(boolean)imgui.invokeExact() && !(boolean)debug.invokeExact()
                    && !(boolean)renderDoc.invokeExact() && !(boolean)dataset.invokeExact();
        }
    }

    // Recheck on each potential copy. A changed debug or generation mode must not
    // inherit the decision from a previous frame or another capture in this frame.
    public static boolean omit(int input) {
        if (!Tune137.compat() || unavailable) return false;
        try {
            if (gate==null) gate=new Gate();
            if (!gate.unused()) { kept++; return false; }
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError fatal) throw fatal;
            if (failure instanceof ThreadDeath fatal) throw fatal;
            unavailable=true;
            return false;
        }
        switch (input) {
            case 0 -> hudless++;
            case 1 -> depth++;
            case 2 -> motion++;
            default -> { return false; }
        }
        return true;
    }

    // Keep the complete original 16-unit loops for both save and restore.
    // The warm final-color compute shader changes the program and texture state.
    // GL image and sampler bindings are not part of this SR version's GlState.
    public static final long FLIP_MASK=1L|64L|128L|256L;
    private static long compactStates,unusedRcas;

    private static final class StateConstructors {
        final MethodHandle full,masked;

        StateConstructors(MethodHandles.Lookup caller) throws ReflectiveOperationException {
            // Look up the same public no-arg constructor as the intercepted NEW
            // from the actual SR caller's module. The mask overload is optional.
            Class<?> type=Class.forName("io.homo.superresolution.core.graphics.opengl.GlState",false,
                    caller.lookupClass().getClassLoader());
            full=caller.findConstructor(type,MethodType.methodType(void.class))
                    .asType(MethodType.methodType(Object.class));
            MethodHandle selected;
            try {
                selected=caller.findConstructor(type,MethodType.methodType(void.class,long.class))
                        .asType(MethodType.methodType(Object.class,long.class));
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                selected=null;
            }
            masked=selected;
        }
    }
    private static StateConstructors constructors;

    // The guard and constructor call live together. There is no shared "next
    // snapshot" flag that could affect another render pass after an exception.
    public static Object flipState(MethodHandles.Lookup caller,boolean warm) throws Throwable {
        if (constructors==null) constructors=new StateConstructors(caller);
        boolean compact=false;
        if (warm && constructors.masked!=null && Tune137.compat() && gate!=null && !unavailable) {
            try {
                compact=gate.unused();
            } catch (Throwable failure) {
                if (failure instanceof VirtualMachineError fatal) throw fatal;
                if (failure instanceof ThreadDeath fatal) throw fatal;
                unavailable=true;
            }
        }
        if (!compact) return (Object)constructors.full.invokeExact();
        Object result=(Object)constructors.masked.invokeExact(FLIP_MASK);
        compactStates++;
        return result;
    }

    private static final class RcasFields {
        private final MethodHandle sharpening,command,buffer;
        RcasFields() throws ReflectiveOperationException {
            ClassLoader loader=SrCapture.class.getClassLoader();
            String base="io.homo.superresolution.thirdparty.fsr2.common.";
            Class<?> context=Class.forName(base+"Fsr2Context",false,loader);
            Class<?> desc=Class.forName(base+"Fsr2DispatchDescription",false,loader);
            var lookup=MethodHandles.publicLookup();
            sharpening=lookup.unreflect(desc.getMethod("enableSharpening"))
                    .asType(MethodType.methodType(boolean.class,Object.class));
            command=lookup.unreflectGetter(desc.getField("commandBuffer"))
                    .asType(MethodType.methodType(Object.class,Object.class));
            buffer=lookup.unreflectGetter(context.getField("fsr2RcasConstantsUBO"))
                    .asType(MethodType.methodType(Object.class,Object.class));
        }
    }
    private static RcasFields fields;
    private static boolean noRcasApi;
    private static Object expectedCommand,expectedBuffer;
    private static Thread expectedThread;

    // The only consumer of this 16-byte buffer is the RCAS pipeline, selected
    // by the original dispatch's enableSharpening(). Never change that decision.
    public static void beforeRcas(Object context,Object desc) {
        if (!Tune137.compat() || noRcasApi || unavailable || gate==null) return;
        try {
            if (fields==null) fields=new RcasFields();
            if ((boolean)fields.sharpening.invokeExact(desc) || !gate.unused()) return;
            Object command=(Object)fields.command.invokeExact(desc);
            Object buffer=(Object)fields.buffer.invokeExact(context);
            if (command==null || buffer==null) return;
            expectedCommand=command;
            expectedBuffer=buffer;
            expectedThread=Thread.currentThread();
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError fatal) throw fatal;
            if (failure instanceof ThreadDeath fatal) throw fatal;
            noRcasApi=true;
        }
    }

    public static void endRcas() {
        if (expectedThread==Thread.currentThread()) {
            expectedThread=null;
            expectedCommand=null;
            expectedBuffer=null;
        }
    }

    public static boolean omitRcas(Object cmd,Object buffer,long offset,long length,java.nio.ByteBuffer data) {
        if (expectedThread==null || expectedThread!=Thread.currentThread()) return false;
        boolean skip=cmd==expectedCommand && buffer==expectedBuffer && offset==0 && length==16
                && data!=null && data.remaining()==16 && Tune137.compat();
        endRcas();
        if (skip) unusedRcas++;
        return skip;
    }

    public static String diagnostics() {
        return "srCapture="+(unavailable?"fallback":gate==null?"idle":"ready")+
                " srHudlessSaved="+hudless+" srDepthSaved="+depth+" srMotionSaved="+motion+
                " srAuxKept="+kept+" srCompactStates="+compactStates+" srRcasSaved="+unusedRcas;
    }
}
