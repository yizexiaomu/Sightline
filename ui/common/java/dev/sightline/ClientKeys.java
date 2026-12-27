package dev.sightline;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

/** Initialized by the loader's physical-client key-registration event. */
final class ClientKeys {
    private static KeyMapping settings;
    private ClientKeys() {}

    static KeyMapping create() {
        settings = new KeyMapping("key.sightline.settings", InputConstants.Type.KEYSYM,
                InputConstants.KEY_F8, "key.category.sightline.controls");
        return settings;
    }

    static void tick() {
        Settings.updateScale();
        if (settings == null) return;
        while (settings.consumeClick()) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.screen == null && mc.level != null) mc.setScreen(new SettingsScreen(null));
        }
    }
}
