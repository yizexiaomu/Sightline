package dev.sightline;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Live client preferences. Configuration IO only runs at startup and when dismissing the dialog. */
public final class Settings {
    public static final int MIN_DISTANCE = 8;
    public static final int MAX_DISTANCE = 512;
    public static final int DEFAULT_DISTANCE = 0;
    public static final int MAX_WORKERS = 12;
    // -1 selects the synchronous path. Zero lets the runtime choose a pool size.
    public static volatile int workers = 0;
    public static volatile boolean enabled = true;
    public static volatile boolean terrain = true;
    public static volatile boolean entities = true;
    public static volatile boolean blockEntities = true;
    public static volatile boolean machines = true;
    public static volatile boolean occlusion = true;
    public static volatile boolean aggressive;
    public static volatile boolean exhaustive;
    public static volatile boolean wallBoost;
    public static volatile boolean stationaryShadows;
    public static volatile boolean dynamicShadows;
    public static volatile boolean lightReuse;
    public static volatile boolean gpuOcclusion = true;
    public static volatile boolean machineBoost = true;
    public static volatile boolean pipelineBoost = true;
    public static volatile boolean adaptive = true;
    public static volatile boolean shadowAvailable;
    // 0 = follow the upscaler, 1/2/3 = cap world scale at 60/50/40 percent.
    public static volatile int scalePreset;
    static volatile Runnable scaleChanged;
    private static int appliedScale;
    public static volatile float worldScale = 1;
    public static volatile int distance = DEFAULT_DISTANCE;

    private static final Logger LOGGER = LoggerFactory.getLogger("Sightline");
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static Path file;

    private Settings() {}

    // Individual missing fields retain their defaults on upgrade.
    private record Config(Boolean enabled, Boolean terrain, Boolean entities, Boolean blockEntities,
                          Boolean occlusion, Boolean aggressive, Boolean exhaustive, Integer distance, Integer workers,
                          Boolean machines, Boolean wallBoost, Integer scalePreset, Boolean stationaryShadows,
                          Boolean dynamicShadows, Boolean gpuOcclusion, Boolean machineBoost,
                          Boolean pipelineBoost, Boolean adaptive, Boolean lightReuse) {}

    static void reset() {
        enabled = terrain = entities = blockEntities = occlusion = machines = true;
        aggressive = exhaustive = wallBoost = stationaryShadows = dynamicShadows = lightReuse = false;
        adaptive = gpuOcclusion = machineBoost = pipelineBoost = true;
        scalePreset = 0;
        distance = DEFAULT_DISTANCE;
        workers = 0;
    }

    static void load(Path configDir) {
        file = configDir.resolve("sightline.json");
        reset();
        if (Files.notExists(file)) {
            save();
            return;
        }
        try {
            Config config = JSON.fromJson(Files.readString(file), Config.class);
            if (config == null) return;
            if (config.enabled != null) enabled = config.enabled;
            if (config.terrain != null) terrain = config.terrain;
            if (config.entities != null) entities = config.entities;
            if (config.blockEntities != null) blockEntities = config.blockEntities;
            if (config.machines != null) machines = config.machines;
            if (config.occlusion != null) occlusion = config.occlusion;
            if (config.aggressive != null) aggressive = config.aggressive;
            if (config.exhaustive != null) exhaustive = config.exhaustive;
            if (config.wallBoost != null) wallBoost = config.wallBoost;
            if (config.stationaryShadows != null) stationaryShadows = wallBoost && config.stationaryShadows;
            if (config.lightReuse != null) lightReuse=config.lightReuse;
            if (config.dynamicShadows != null) dynamicShadows = stationaryShadows && config.dynamicShadows;
            if (config.gpuOcclusion != null) gpuOcclusion = config.gpuOcclusion;
            if (config.machineBoost != null) machineBoost = config.machineBoost;
            if (config.pipelineBoost != null) pipelineBoost = config.pipelineBoost;
            if (config.adaptive != null) adaptive = config.adaptive;
            if (config.scalePreset != null) scalePreset = Math.max(0, Math.min(3, config.scalePreset));
            if (config.workers != null) workers = Math.max(-1, Math.min(MAX_WORKERS, config.workers));
            if (config.distance != null) distance = config.distance == 0 ? 0
                    : Math.max(MIN_DISTANCE, Math.min(MAX_DISTANCE, config.distance));
        } catch (IOException | JsonParseException ex) {
            LOGGER.warn("Could not read {}. Continuing with defaults.", file, ex);
        }
    }

    static void save() {
        if (file == null) return;
        Config current = new Config(enabled, terrain, entities, blockEntities, occlusion,
                aggressive, exhaustive, distance, workers, machines, wallBoost, scalePreset, stationaryShadows,
                dynamicShadows, gpuOcclusion, machineBoost, pipelineBoost, adaptive, lightReuse);
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), "sightline-", ".tmp");
            try {
                Files.writeString(temp, JSON.toJson(current) + System.lineSeparator());
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException ex) {
            LOGGER.warn("Could not save {}. Changes remain active for this session.", file, ex);
        }
    }

    // Apply changes between frames using Super Resolution's normal resize and history reset.
    // Never write the other mod's ratio or change a user's frame generation settings.
    static void updateScale() {
        Runnable handler = scaleChanged;
        int request = enabled ? scalePreset : 0;
        if (handler == null || request == appliedScale) return;
        int previous = appliedScale;
        float old = worldScale;
        appliedScale = request;
        worldScale = switch (request) { case 1 -> .6f; case 2 -> .5f; case 3 -> .4f; default -> 1f; };
        try {
            handler.run();
            Visibility.sceneChanged();
        } catch (RuntimeException | LinkageError failed) {
            worldScale = old;
            appliedScale = previous;
            scalePreset = previous;
            scaleChanged = null;
            LOGGER.warn("Could not change world scale. Restoring the previous size.", failed);
            try { handler.run(); } catch (RuntimeException | LinkageError ignored) { }
        }
    }
}
