package matelink;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class MenuScreen extends Screen {
    MenuScreen() {
        super(Component.literal("MateLink"));
    }

    @Override
    protected void init() {
        int x = width / 2 - 100, y = height / 2 - 34;
        addRenderableWidget(Button.builder(label("Teammate glow", MateLink.glow), b -> {
            MateLink.glow = !MateLink.glow;
            b.setMessage(label("Teammate glow", MateLink.glow));
            MateLink.saveSettings();
        }).bounds(x, y, 200, 20).build());
        addRenderableWidget(Button.builder(label("Armour alerts", MateLink.armorAlert), b -> {
            MateLink.armorAlert = !MateLink.armorAlert;
            b.setMessage(label("Armour alerts", MateLink.armorAlert));
            MateLink.saveSettings();
        }).bounds(x, y + 24, 200, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
            .bounds(x, y + 48, 200, 20).build());
    }

    private static Component label(String name, boolean on) {
        return Component.literal(name + ": " + (on ? "ON" : "OFF"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
