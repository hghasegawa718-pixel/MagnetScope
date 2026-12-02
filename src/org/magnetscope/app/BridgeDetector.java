package org.magnetscope.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Bounded probe for the standard local challenge solver and body relay used by the
 * task emulator (10.0.2.2 is the host from inside Android). Nothing is auto-enabled
 * on a device where these services are absent, and an explicit user choice wins.
 */
public final class BridgeDetector {
    public static final String SOLVER = "http://10.0.2.2:8194";
    public static final String RELAY = "http://10.0.2.2:8192/?url=";
    private static final int TIMEOUT_MS = 1200;

    public static final class Result {
        public final String solver, relay;
        Result(String solver, String relay) { this.solver = solver; this.relay = relay; }
        public boolean any() { return !solver.isEmpty() || !relay.isEmpty(); }
    }

    private static boolean listening(String host, int port) {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
            return socket.isConnected();
        } catch (IOException failure) { return false; }
        finally { try { socket.close(); } catch (IOException ignored) { } }
    }

    /** FlareSolverr exposes sessions.list on /v1; a 200 with status ok proves it is usable. */
    static boolean solverReady() {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new java.net.URL(SOLVER + "/v1").openConnection(java.net.Proxy.NO_PROXY);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setDoOutput(true);
            byte[] payload = "{\"cmd\":\"sessions.list\"}".getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = connection.getOutputStream()) { out.write(payload); }
            int code = connection.getResponseCode();
            String body;
            try (InputStream in = connection.getInputStream()) {
                body = new String(read(in), StandardCharsets.UTF_8);
            } catch (IOException error) { body = ""; }
            return isSolverOk(code, body);
        } catch (IOException failure) { return false; }
        finally { if (connection != null) connection.disconnect(); }
    }

    /** Probe the HTTP body relay contract rather than accepting any open TCP port 8192. */
    static boolean relayReady() {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new java.net.URL(RELAY).openConnection(java.net.Proxy.NO_PROXY);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            int code = connection.getResponseCode();
            InputStream stream = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String body = stream == null ? "" : new String(read(stream), StandardCharsets.UTF_8);
            return isRelayOk(code, body);
        } catch (IOException failure) { return false; }
        finally { if (connection != null) connection.disconnect(); }
    }

    /** Pure contract check, kept separate from the socket so it can be tested offline. */
    static boolean isSolverOk(int code, String body) {
        return code == 200 && body != null && body.contains("\"status\"") && body.contains("ok");
    }

    /** Only accept an actual MagnetScope local body relay response on empty url parameter. */
    static boolean isRelayOk(int code, String body) {
        if (code != 400 && code != 502) return false;
        if (body == null) return false;
        String lower = body.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("bad gateway") || lower.contains("<html")) return false;
        return lower.contains("url") || lower.contains("https") || lower.contains("upstream") || lower.contains("relay");
    }

    /** Only probe 10.0.2.2 inside an Android emulator; never touch 10.0.2.2 on physical LANs (including Treble GSI ROMs). */
    static boolean isEmulatorHost() {
        try {
            String fp = safeLower(android.os.Build.FINGERPRINT);
            String model = safeLower(android.os.Build.MODEL);
            String hw = safeLower(android.os.Build.HARDWARE);
            String prod = safeLower(android.os.Build.PRODUCT);
            String brand = safeLower(android.os.Build.BRAND);
            String dev = safeLower(android.os.Build.DEVICE);
            return fp.contains("emulator") || fp.contains("sdk_gphone")
                || model.contains("emulator") || model.contains("android sdk built for") || model.contains("sdk_gphone")
                || hw.contains("goldfish") || hw.contains("ranchu") || hw.contains("vbox86") || hw.contains("nox")
                || prod.contains("sdk") || prod.contains("emulator") || prod.contains("simulator")
                || (brand.startsWith("generic") && dev.startsWith("generic"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** True only when running on a physical Android device (false on desktop JVM unit tests and Android emulators). */
    static boolean isPhysicalAndroidDevice() {
        try {
            String hw = safeLower(android.os.Build.HARDWARE);
            String fp = safeLower(android.os.Build.FINGERPRINT);
            if (hw.isEmpty() && fp.isEmpty()) return false;
            return !isEmulatorHost();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String safeLower(String s) {
        return s == null ? "" : s.toLowerCase(java.util.Locale.ROOT);
    }

    static byte[] read(InputStream in) throws IOException {
        try (InputStream src = in) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int n;
            while (out.size() < 8192 && (n = src.read(buffer, 0, Math.min(buffer.length, 8192 - out.size()))) > 0) {
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    public static Result detect() {
        if (!isEmulatorHost()) return new Result("", "");
        String solver = solverReady() ? SOLVER : "";
        String relay = relayReady() ? RELAY : "";
        return new Result(solver, relay);
    }
}

