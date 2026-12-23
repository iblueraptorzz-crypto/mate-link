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
import net.minecraft.world.phys.Vec3;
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
    private final Path posFile = FabricLoader.getInstance().getConfigDir().resolve("matelink-hud.txt");
    private Relay relay;
    private String code;
    private int ticks;
    private int hudX = 5, hudY = 5, hudW, hudH, grabX, grabY;
    private int alertX = 5, alertY = 60, alertW, alertH, dragging;
    private boolean chatOpen;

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
                if (pos.length > 3) {
                    alertX = Integer.parseInt(pos[2]);
                    alertY = Integer.parseInt(pos[3]);
                }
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
                if (relay == null || click.button() != 0) return true;
                double x = click.x(), y = click.y();
                if (x >= hudX && x <= hudX + hudW && y >= hudY && y <= hudY + hudH) {
                    dragging = 1;
                    grabX = (int) x - hudX;
                    grabY = (int) y - hudY;
                } else if (x >= alertX && x <= alertX + alertW && y >= alertY && y <= alertY + alertH) {
                    dragging = 2;
                    grabX = (int) x - alertX;
                    grabY = (int) y - alertY;
                } else {
                    return true;
                }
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
            int sw = window.getGuiScaledWidth(), sh = window.getGuiScaledHeight();
            if (dragging != 0) {
                int x = (int) (mc.mouseHandler.xpos() * sw / window.getScreenWidth()) - grabX;
                int y = (int) (mc.mouseHandler.ypos() * sh / window.getScreenHeight()) - grabY;
                if (dragging == 1) { hudX = x; hudY = y; } else { alertX = x; alertY = y; }
            }

            String here = server(mc);
            String dim = mc.level.dimension().identifier().getPath();
            float partial = delta.getGameTimeDeltaPartialTick(true);
            Vec3 eye = mc.player.getEyePosition(partial);
            float yaw = mc.player.getViewYRot(partial);
            List<String> lines = new ArrayList<>();
            List<String> alerts = new ArrayList<>();
            for (var e : mates.entrySet()) {
                Mate m = e.getValue();
                if (System.currentTimeMillis() - m.seen > 5000) continue;
                boolean same = m.server.equals(here);
                double bearing = Math.toDegrees(Math.atan2(-(m.x + 0.5 - eye.x), m.z + 0.5 - eye.z));
                boolean facing = same && m.dim.equals(dim)
                    && Math.abs(Math.IEEEremainder(bearing - yaw, 360)) < 15;
                lines.add(String.format("%s  %.1f", e.getKey(), m.hp / 2) + (facing ? " \u00a7a\u2714" : ""));
                lines.add(same ? "X: " + m.x + " Y: " + m.y + " Z: " + m.z : "Different server");
                if (!m.armor.equals("-")) {
                    for (String piece : m.armor.split(",")) {
                        String[] a = piece.split(":");
                        alerts.add(e.getKey() + ": " + a[0] + " is at " + a[1] + " durability");
                    }
                }
            }

            // placeholders so there is something to drag
            if (lines.isEmpty() && chatOpen) {
                lines.add("Teammate  10.0");
                lines.add("X: 0 Y: 0 Z: 0");
            }
            if (!armorAlert) alerts.clear();
            else if (alerts.isEmpty() && chatOpen) alerts.add("Teammate: Helmet is at 100 durability");

            hudW = width(mc, lines);
            hudH = lines.size() * 10;
            alertW = width(mc, alerts);
            alertH = alerts.size() * 10;
            hudX = Math.max(0, Math.min(hudX, sw - hudW));
            hudY = Math.max(0, Math.min(hudY, sh - hudH));
            alertX = Math.max(0, Math.min(alertX, sw - alertW));
            alertY = Math.max(0, Math.min(alertY, sh - alertH));
            for (int i = 0; i < lines.size(); i++) {
                Draw.text(g, mc.font, lines.get(i), hudX, hudY + i * 10, 0xFFFFFFFF);
            }
            for (int i = 0; i < alerts.size(); i++) {
                Draw.text(g, mc.font, alerts.get(i), alertX, alertY + i * 10, 0xFFFF5555);
            }
        });
    }

    private static int width(Minecraft mc, List<String> lines) {
        int w = 0;
        for (String line : lines) w = Math.max(w, mc.font.width(line));
        return w;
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
                damaged.add(names[i] + ":" + (item.getMaxDamage() - item.getDamageValue()));
            }
        }
        return damaged.isEmpty() ? "-" : String.join(",", damaged);
    }

    private void drop() {
        if (dragging == 0) return;
        dragging = 0;
        try {
            Files.writeString(posFile, hudX + "," + hudY + "," + alertX + "," + alertY);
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
