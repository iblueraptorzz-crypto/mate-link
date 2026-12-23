package matelink;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class MateLink implements ClientModInitializer {
    record Mate(String server, String dim, float hp, float max, int x, int y, int z, long seen) {}

    private final Map<String, Mate> mates = new ConcurrentHashMap<>();
    private final Path file = FabricLoader.getInstance().getConfigDir().resolve("matelink.txt");
    private Relay relay;
    private String code;
    private int ticks;

    @Override
    public void onInitializeClient() {
        try {
            if (Files.exists(file)) start(Files.readString(file).trim());
        } catch (Exception e) {
            System.err.println("MateLink could not load saved code: " + e);
        }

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
            int y = 5;
            for (var e : mates.entrySet()) {
                Mate m = e.getValue();
                if (System.currentTimeMillis() - m.seen > 5000) continue;
                int color = m.hp > m.max * 0.5f ? 0xFF55FF55 : m.hp > m.max * 0.25f ? 0xFFFFFF55 : 0xFFFF5555;
                Draw.text(g, mc.font, String.format("%s  %.1f/%.0f hearts", e.getKey(), m.hp / 2, m.max / 2), 5, y, color);
                String where = m.server.equals(server(mc))
                    ? "XYZ " + m.x + " " + m.y + " " + m.z + "  (" + m.dim + ")"
                    : "On a different server";
                Draw.text(g, mc.font, where, 5, y + 10, 0xFFFFFFFF);
                y += 24;
            }
        });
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
            "" + p.getBlockX(), "" + p.getBlockY(), "" + p.getBlockZ()));
    }

    private void receive(String message) {
        String[] s = message.split("\n");
        Minecraft mc = Minecraft.getInstance();
        if (s.length != 8 || (mc.player != null && s[0].equals(mc.player.getGameProfile().name()))) return;
        mates.put(s[0], new Mate(s[1], s[2], Float.parseFloat(s[3]), Float.parseFloat(s[4]),
            Integer.parseInt(s[5]), Integer.parseInt(s[6]), Integer.parseInt(s[7]), System.currentTimeMillis()));
    }
}
