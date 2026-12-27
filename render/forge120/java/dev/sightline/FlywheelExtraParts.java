package dev.sightline;

import dev.engine_room.flywheel.api.instance.Instance;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Create 6.0.8 deliberately leaves e.g. pipe contents and burner flames out of
 * the block-breaking overlay. Inspect only the audited fields for those parts.
 * A missing or inaccessible optional field leaves that part with Flywheel.
 */
final class FlywheelExtraParts {
    private static final Field[] NONE = new Field[0];
    private static final ClassValue<Field[]> FIELDS = new ClassValue<>() {
        @Override protected Field[] computeValue(Class<?> type) {
            Class<?> owner = type;
            String names = switch (type.getName()) {
                case "com.simibubi.create.content.contraptions.elevator.ElevatorPulleyVisual" ->
                        "belt halfBelt coil magnet";
                case "com.simibubi.create.content.contraptions.pulley.HosePulleyVisual",
                     "com.simibubi.create.content.contraptions.pulley.RopePulleyVisual" -> {
                    owner = type.getSuperclass();
                    yield "rope";
                }
                case "com.simibubi.create.content.fluids.pipes.GlassPipeVisual" -> "stream surface";
                case "com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorVisual" -> "guards boxes rigging";
                case "com.simibubi.create.content.logistics.packagePort.frogport.FrogportVisual" -> "tongue rig box";
                case "com.simibubi.create.content.logistics.packager.PackagerVisual" -> "hatch tray";
                case "com.simibubi.create.content.processing.burner.BlazeBurnerVisual" ->
                        "head smallRods largeRods flame goggles hat";
                case "com.simibubi.create.content.trains.signal.SignalVisual" -> "signalOverlay";
                case "dev.engine_room.flywheel.lib.visual.util.SmartRecycler" -> "recyclers";
                case "dev.engine_room.flywheel.lib.visual.util.InstanceRecycler" -> "instances";
                default -> null;
            };
            if (names == null) return NONE;
            ArrayList<Field> result = new ArrayList<>();
            for (String name : names.split(" ")) {
                try {
                    Field field = owner.getDeclaredField(name);
                    if (!Modifier.isStatic(field.getModifiers()) && field.trySetAccessible()) result.add(field);
                } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
                    // Keep using the supported collector, even if optional fields differ.
                }
            }
            return result.toArray(NONE);
        }
    };

    private FlywheelExtraParts() {}

    static void collect(Object owner, Consumer<Instance> out) {
        for (Field field : FIELDS.get(owner.getClass())) {
            try {
                Object value = field.get(owner);
                if (value instanceof Instance instance) out.accept(instance);
                else if (value instanceof List<?> list) {
                    for (int i = 0; i < list.size(); i++) {
                        if (list.get(i) instanceof Instance instance) out.accept(instance);
                    }
                } else if (value instanceof Map<?, ?> map) {
                    for (Object recycler : map.values()) if (recycler != null) collect(recycler, out);
                } else if (value != null) {
                    collect(value, out);
                }
            } catch (IllegalAccessException unavailable) {
                // An inaccessible part is not owned by Sightline.
            }
        }
    }
}
