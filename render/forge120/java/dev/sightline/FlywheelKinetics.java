package dev.sightline;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.lib.instance.ColoredLitInstance;
import java.util.concurrent.atomic.LongAdder;

/** Decisions shared by the render-thread collector and Create's visual tick hook. */
public final class FlywheelKinetics {
    public interface Rotor {
        /** Exact single-part visuals only. Subclasses can own extra models. */
        Instance sightline$singleRotor();
    }
    private static final LongAdder unchanged=new LongAdder(), changed=new LongAdder();
    private static long rotors, keptLayouts, changedLayouts, originChanges;
    private FlywheelKinetics() {}

    public static boolean active() {
        return Settings.enabled && Settings.machines && Settings.machineBoost;
    }

    public static int rgba(ColoredLitInstance instance) {
        return (instance.red&255)<<24 | (instance.green&255)<<16 | (instance.blue&255)<<8 | instance.alpha&255;
    }

    public static boolean unchanged(int before,ColoredLitInstance instance) {
        if (before==rgba(instance)) {
            unchanged.increment();
            return true;
        }
        changed.increment();
        return false;
    }

    static void rotor() { rotors++; }
    static void layout(boolean same,boolean moved) {
        if (same) keptLayouts++; else changedLayouts++;
        if (moved) originChanges++;
    }
    public static String diagnostics() {
        return "kineticClean="+unchanged.sum()+" kineticDirty="+changed.sum()+" singleRotors="+rotors
                +" stableMasks="+keptLayouts+" changedMasks="+changedLayouts+" originChanges="+originChanges;
    }
}
