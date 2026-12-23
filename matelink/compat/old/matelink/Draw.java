package matelink;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

final class Draw {
    static void text(GuiGraphics g, Font font, String s, int x, int y, int color) {
        g.drawString(font, s, x, y, color);
    }
}
