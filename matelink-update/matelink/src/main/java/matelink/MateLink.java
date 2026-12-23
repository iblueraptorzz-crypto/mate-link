package matelink;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.ChatScreen;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class MateLink implements ClientModInitializer {
    record Mate(String server, String dim, float hp, float max, int x, int y, int z, String armor, long seen) {}

    private static final Map<String, Mate> mates = new ConcurrentHashMap<>();
    private final Path file = FabricLoader.getInstance().getConfigDir().resolve("matelink.txt");
    static boolean glow = false, armorAlert = true;
    private static final Path settingsFile = FabricLoader.getInstance().getConfigDir().resolve("matelink-settings.txt");
    private Relay relay;
    private String code;
    private int ticks;
    private final Path posFile = FabricLoader.getInstance().getConfigDir().resolve("matelink-hud.txt");
    private int hudX = 5, hudY = 5, hudW, hudH, grabX, grabY;
    private boolean chatOpen, dragging;

    @Override
    public void onInitializeClient() {
        try {
            if (Files.exists(file)) start(Files.readString(file).trim());
        } catch (Exception e) {
            System.err.println("MateLink could not load saved code: " + e);
        }

        try {
            if (Files.exists(posFile)) {
                String[] pos = Files.readString(posFile).trim().split(",");
                hudX = Integer.parseInt(pos[0]);
                hudY = Integer.parseInt(pos[1]);
            }
        } catch (Exception e) {
            System.err.println("MateLink could not load HUD position: " + e);
        }

        try {
            if (Files.exists(settingsFile)) {
                String[] set = Files.readString(settingsFile).trim().split(",");
                glow = Boolean.parseBoolean(set[0]);
                armorAlert = Boolean.parseBoolean(set[1]);
            }
        } catch (Exception e) {
            System.err.println("MateLink could not load settings: " + e);
        }

        KeyMapping menuKey = Compat.registerKey(new KeyMapping("key.matelink.menu",
            InputConstants.Type.KEYSYM, InputConstants.KEY_M,
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("matelink", "main"))));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (menuKey.consumeClick()) Compat.open(mc, new MenuScreen());
        });

        // Drag the HUD with the left mouse button while chat is open
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (!(screen instanceof ChatScreen)) return;
            chatOpen = true;
            ScreenEvents.remove(screen).register(closed -> {
                chatOpen = false;
                drop();
            });
            ScreenMouseEvents.allowMouseClick(screen).register((current, click) -> {
                if (relay == null || click.button() != 0
                    || click.x() < hudX || click.x() > hudX + hudW
                    || click.y() < hudY || click.y() > hudY + hudH) return true;
                dragging = true;
                grabX = (int) click.x() - hudX;
                grabY = (int) click.y() - hudY;
                return false;
            });
            ScreenMouseEvents.allowMouseRelease(screen).register((current, click) -> {
                drop();
                return true;
            });
        });

        ClientCommandRegistrationCallback.EVENT.register((d, access) -> d.register(
            lit("mate")
                .then(lit("create").executes(c -> join(c.getSource(), newCode())))
                .then(lit("join").then(RequiredArgumentBuilder
                    .<FabricClientCommandSource, String>argument("code", StringArgumentType.word())
                    .executes(c -> join(c.getSource(), StringArgumentType.getString(c, "code")))))
                .then(lit("code").executes(c -> say(c.getSource(),
                    code == null ? "You're not in a team." : "Team code: " + code)))
                .then(lit("leave").executes(c -> {
                    stop();
                    try { Files.deleteIfExists(file); } catch (Exception ignored) {}
                    return say(c.getSource(), "Left the team.");
                }))));

        ClientTickEvents.END_CLIENT_TICK.register(this::tick);

        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("matelink", "hud"), (g, delta) -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || relay == null) return;
            var window = mc.getWindow();
            if (dragging) {
                int mouseX = (int) (mc.mouseHandler.xpos() * window.getGuiScaledWidth() / window.getScreenWidth());
                int mouseY = (int) (mc.mouseHandler.ypos() * window.getGuiScaledHeight() / window.getScreenHeight());
                hudX = mouseX - grabX;
                hudY = mouseY - grabY;
            }
            // keep it on screen
            hudX = Math.max(0, Math.min(hudX, window.getGuiScaledWidth() - hudW));
            hudY = Math.max(0, Math.min(hudY, window.getGuiScaledHeight() - hudH));

            List<String> lines = new ArrayList<>();
            for (var e : mates.entrySet()) {
                Mate m = e.getValue();
                if (System.currentTimeMillis() - m.seen > 5000) continue;
                lines.add(String.format("%s  %.1f", e.getKey(), m.hp / 2));
                lines.add(m.server.equals(server(mc))
                    ? "X: " + m.x + " Y: " + m.y + " Z: " + m.z
                    : "Different server");
            }
            // placeholder so there is something to drag before a mate joins
            if (lines.isEmpty() && chatOpen) {
                lines.add("Teammate  10.0");
                lines.add("X: 0 Y: 0 Z: 0");
            }

            if (armorAlert) {
                List<String> alerts = new ArrayList<>();
                for (var e : mates.entrySet()) {
                    Mate m = e.getValue();
                    if (System.currentTimeMillis() - m.seen > 5000 || m.armor.equals("-")) continue;
                    alerts.add("! " + e.getKey() + " armour: " + m.armor);
                }
                // top left, or under the HUD if the HUD is sitting there
                int top = !lines.isEmpty() && hudX < 200 && hudY < 5 + alerts.size() * 10
                    ? hudY + lines.size() * 10 + 4 : 5;
                for (int i = 0; i < alerts.size(); i++) {
                    Draw.text(g, mc.font, alerts.get(i), 5, top + i * 10, 0xFFFF5555);
                }
            }

            hudW = 0;
            hudH = lines.size() * 10;
            for (int i = 0; i < lines.size(); i++) {
                hudW = Math.max(hudW, mc.font.width(lines.get(i)));
                Draw.text(g, mc.font, lines.get(i), hudX, hudY + i * 10, 0xFFFFFFFF);
            }
        });
    }

    static void saveSettings() {
        try {
            Files.writeString(settingsFile, glow + "," + armorAlert);
        } catch (Exception e) {
            System.err.println("MateLink could not save settings: " + e);
        }
    }

    public static boolean shouldGlow(Entity entity) {
        if (!glow || !(entity instanceof Player player)) return false;
        Mate mate = mates.get(player.getGameProfile().name());
        return mate != null && System.currentTimeMillis() - mate.seen < 5000;
    }

    private static String armor(Player player) {
        EquipmentSlot[] slots = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
        String[] names = {"Helmet", "Chest", "Legs", "Boots"};
        List<String> damaged = new ArrayList<>();
        for (int i = 0; i < slots.length; i++) {
            var item = player.getItemBySlot(slots[i]);
            if (item.isDamageableItem() && item.getDamageValue() > 0) {
                int left = 100 * (item.getMaxDamage() - item.getDamageValue()) / item.getMaxDamage();
                damaged.add(names[i] + " " + left + "%");
            }
        }
        return damaged.isEmpty() ? "-" : String.join(", ", damaged);
    }

    private void drop() {
        if (!dragging) return;
        dragging = false;
        try {
            Files.writeString(posFile, hudX + "," + hudY);
        } catch (Exception e) {
            System.err.println("MateLink could not save HUD position: " + e);
        }
    }

    private static LiteralArgumentBuilder<FabricClientCommandSource> lit(String name) {
        return LiteralArgumentBuilder.literal(name);
    }

    private static int say(FabricClientCommandSource source, String text) {
        source.sendFeedback(Component.literal(text));
        return 1;
    }

    private static String newCode() {
        String chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        SecureRandom random = new SecureRandom();
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 10; i++) s.append(chars.charAt(random.nextInt(chars.length())));
        return s.toString();
    }

    private int join(FabricClientCommandSource source, String newCode) {
        try {
            start(newCode.toUpperCase());
            Files.writeString(file, code);
            return say(source, "Team code: " + code + " (friend types /mate join " + code + ")");
        } catch (Exception e) {
            return say(source, "Couldn't join: " + e.getMessage());
        }
    }

    private void start(String newCode) throws Exception {
        stop();
        relay = new Relay(newCode, this::receive);
        code = newCode;
    }

    private void stop() {
        if (relay != null) relay.close();
        relay = null;
        code = null;
        mates.clear();
    }

    private static String server(Minecraft mc) {
        return mc.getCurrentServer() == null ? "local" : mc.getCurrentServer().ip.toLowerCase();
    }

    private void tick(Minecraft mc) {
        if (relay == null || mc.player == null || mc.level == null || ++ticks % 20 != 0) return;
        var p = mc.player;
        relay.send(String.join("\n",
            p.getGameProfile().name(), server(mc), mc.level.dimension().identifier().getPath(),
            "" + p.getHealth(), "" + p.getMaxHealth(),
            "" + p.getBlockX(), "" + p.getBlockY(), "" + p.getBlockZ(), armor(p)));
    }

    private void receive(String message) {
        String[] s = message.split("\n");
        Minecraft mc = Minecraft.getInstance();
        if (s.length != 9 || (mc.player != null && s[0].equals(mc.player.getGameProfile().name()))) return;
        mates.put(s[0], new Mate(s[1], s[2], Float.parseFloat(s[3]), Float.parseFloat(s[4]),
            Integer.parseInt(s[5]), Integer.parseInt(s[6]), Integer.parseInt(s[7]), s[8], System.currentTimeMillis()));
    }
}
