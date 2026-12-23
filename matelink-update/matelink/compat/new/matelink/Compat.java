package matelink;

import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

final class Compat {
    static KeyMapping registerKey(KeyMapping key) {
        return KeyMappingHelper.registerKeyMapping(key);
    }

    // 26.1 has setScreen on Minecraft, 26.2 moved it to Gui
    static void open(Minecraft mc, Screen screen) {
        try {
            Object target = mc;
            try {
                Minecraft.class.getMethod("setScreen", Screen.class);
            } catch (NoSuchMethodException moved) {
                target = mc.gui;
            }
            target.getClass().getMethod("setScreen", Screen.class).invoke(target, screen);
        } catch (ReflectiveOperationException e) {
            System.err.println("MateLink could not open the menu: " + e);
        }
    }
}
