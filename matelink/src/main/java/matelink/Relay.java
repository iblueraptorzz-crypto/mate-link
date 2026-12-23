package matelink;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Tiny MQTT-over-WebSocket client. Messages are encrypted with the team code. */
final class Relay {
    private static final URI BROKER = URI.create("wss://broker.hivemq.com:8884/mqtt");
    private final HttpClient http = HttpClient.newHttpClient();
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;
    private final String topic;
    private final Consumer<String> onMessage;
    private volatile WebSocket socket;
    private volatile boolean connecting, closed;
    private CompletableFuture<?> queue = CompletableFuture.completedFuture(null);
    private int sends;

    Relay(String code, Consumer<String> onMessage) throws Exception {
        this.onMessage = onMessage;
        var spec = new PBEKeySpec(code.toCharArray(), "matelink-v1".getBytes(), 100_000, 128);
        byte[] raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        key = new SecretKeySpec(raw, "AES");
        topic = "matelink/" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw), 0, 16);
        connect();
    }

    private void connect() {
        connecting = true;
        http.newWebSocketBuilder().subprotocols("mqtt").buildAsync(BROKER, new Listener()).whenComplete((ws, error) -> {
            connecting = false;
            if (ws == null) return;
            if (closed) { ws.abort(); return; }
            socket = ws;
            var connect = new ByteArrayOutputStream();
            string(connect, "MQTT");
            connect.writeBytes(new byte[] {4, 2, 0, 60}); // v3.1.1, clean session, 60s keepalive
            string(connect, "ml" + Long.toHexString(random.nextLong()));
            packet(0x10, connect.toByteArray());
            var sub = new ByteArrayOutputStream();
            sub.writeBytes(new byte[] {0, 1});
            string(sub, topic);
            sub.write(0);
            packet(0x82, sub.toByteArray());
        });
    }

    synchronized void send(String message) {
        if (socket == null || socket.isOutputClosed()) {
            if (!connecting && !closed) connect();
            return;
        }
        try {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            var body = new ByteArrayOutputStream();
            string(body, topic);
            body.writeBytes(iv);
            body.writeBytes(crypt(Cipher.ENCRYPT_MODE, iv, message.getBytes(StandardCharsets.UTF_8)));
            packet(0x30, body.toByteArray());
            if (++sends % 30 == 0) packet(0xC0, new byte[0]); // ping
        } catch (Exception e) {
            System.err.println("MateLink send failed: " + e);
        }
    }

    void close() {
        closed = true;
        if (socket != null) socket.abort();
    }

    private byte[] crypt(int mode, byte[] iv, byte[] data) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, key, new GCMParameterSpec(128, iv));
        return c.doFinal(data);
    }

    private static void string(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.write(b.length >> 8);
        out.write(b.length);
        out.writeBytes(b);
    }

    private synchronized void packet(int type, byte[] body) {
        var out = new ByteArrayOutputStream();
        out.write(type);
        int length = body.length;
        do {
            out.write(length % 128 | (length >= 128 ? 128 : 0));
            length /= 128;
        } while (length > 0);
        out.writeBytes(body);
        WebSocket ws = socket;
        queue = queue.handle((a, b) -> null)
            .thenCompose(x -> ws.sendBinary(ByteBuffer.wrap(out.toByteArray()), true));
    }

    private final class Listener implements WebSocket.Listener {
        private byte[] pending = new byte[0];

        @Override
        public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
            byte[] all = Arrays.copyOf(pending, pending.length + data.remaining());
            data.get(all, pending.length, data.remaining());
            int start = 0;
            while (start < all.length) {
                int i = start + 1, length = 0, shift = 0, b;
                do {
                    if (i >= all.length || shift > 21) { b = -1; break; }
                    b = all[i++] & 255;
                    length |= (b & 127) << shift;
                    shift += 7;
                } while (b >= 128);
                if (b < 0 || i + length > all.length) break;
                if ((all[start] & 0xF0) == 0x30) read(Arrays.copyOfRange(all, i, i + length));
                start = i + length;
            }
            pending = Arrays.copyOfRange(all, start, all.length);
            if (pending.length > 65536) ws.abort();
            ws.request(1);
            return null;
        }

        private void read(byte[] body) {
            try {
                int offset = 2 + ((body[0] & 255) << 8 | (body[1] & 255));
                byte[] iv = Arrays.copyOfRange(body, offset, offset + 12);
                byte[] data = Arrays.copyOfRange(body, offset + 12, body.length);
                if (!closed) onMessage.accept(new String(crypt(Cipher.DECRYPT_MODE, iv, data), StandardCharsets.UTF_8));
            } catch (Exception ignored) {
                // not from our team, or damaged
            }
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int status, String reason) {
            socket = null;
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            socket = null;
        }
    }
}
