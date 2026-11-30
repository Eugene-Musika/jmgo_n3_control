package com.jmgo.n3control;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight embedded HTTP server on port 8788 serving the Web/TV dashboard and JSON API.
 * Supports toggling remote LAN access on (0.0.0.0:8788) vs off (127.0.0.1:8788 loopback only).
 */
public final class WebServer {
    public static final int PORT = 8788;

    private final Context ctx;
    private final ControlEngine engine;
    private final Runnable onLanguageConfigured;
    private volatile ServerSocket serverSocket;
    private volatile boolean boundLanMode = true;
    private ExecutorService pool;
    private volatile boolean running = false;
    private byte[] cachedIndexHtml;

    public WebServer(Context ctx, ControlEngine engine, Runnable onLanguageConfigured) {
        this.ctx = ctx.getApplicationContext();
        this.engine = engine;
        this.onLanguageConfigured = onLanguageConfigured;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        pool = Executors.newCachedThreadPool();
        Thread acceptThread = new Thread(this::acceptLoop, "jmgo-n3-http");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Throwable ignored) {}
        serverSocket = null;
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    private void rebindAsyncIfNeeded(boolean wantLan) {
        if (this.boundLanMode == wantLan && serverSocket != null && !serverSocket.isClosed()) {
            return;
        }
        ExecutorService p = this.pool;
        if (p != null && !p.isShutdown()) {
            p.execute(() -> {
                try { Thread.sleep(120L); } catch (InterruptedException ignored) {}
                try {
                    ServerSocket cur = this.serverSocket;
                    if (cur != null && this.boundLanMode != wantLan) {
                        cur.close();
                    }
                } catch (Throwable ignored) {}
            });
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                boolean allowLan = engine.getConfig().lanAccessEnabled;
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                if (allowLan) {
                    ss.bind(new InetSocketAddress(PORT));
                } else {
                    ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT));
                }
                this.boundLanMode = allowLan;
                this.serverSocket = ss;
                while (running && !ss.isClosed()) {
                    Socket client = ss.accept();
                    ExecutorService p = this.pool;
                    if (p != null && !p.isShutdown()) {
                        p.execute(() -> handleClient(client));
                    } else {
                        client.close();
                    }
                }
            } catch (Throwable t) {
                if (!running) break;
                try { Thread.sleep(300L); } catch (InterruptedException e) { break; }
            }
        }
    }

    private byte[] loadIndexHtml() {
        if (cachedIndexHtml != null) return cachedIndexHtml;
        try {
            cachedIndexHtml = readAsset("index.html");
            return cachedIndexHtml;
        } catch (IOException e) {
            Log.e("N3Control", "Could not load dashboard", e);
            return "<h1>Error loading the dashboard</h1>".getBytes(StandardCharsets.UTF_8);
        }
    }

    private byte[] readAsset(String name) throws IOException {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        }
    }

    private void handleClient(Socket sock) {
        try {
            InetAddress remoteAddr = sock.getInetAddress();
            boolean isLoopback = (remoteAddr != null && remoteAddr.isLoopbackAddress());
            if (!isLoopback && !engine.getConfig().lanAccessEnabled) {
                sendResponse(sock.getOutputStream(), "403 Forbidden", "text/plain; charset=utf-8",
                        "Remote LAN access is disabled on projector".getBytes(StandardCharsets.UTF_8));
                return;
            }

            sock.setSoTimeout(8000);
            BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split("\\s+");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.ROOT);
            String rawPath = parts[1];
            int qIdx = rawPath.indexOf('?');
            String path = qIdx >= 0 ? rawPath.substring(0, qIdx) : rawPath;

            int contentLength = 0;
            String header;
            while ((header = readLine(in)) != null && !header.isEmpty()) {
                int colon = header.indexOf(':');
                if (colon > 0) {
                    String hk = header.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String hv = header.substring(colon + 1).trim();
                    if ("content-length".equals(hk)) {
                        try { contentLength = Integer.parseInt(hv); } catch (NumberFormatException ignored) {}
                    }
                }
            }

            if ("OPTIONS".equals(method)) {
                sendResponse(out, "204 No Content", "text/plain", new byte[0]);
                return;
            }

            String bodyStr = "";
            if (contentLength > 0 && contentLength <= 262144) {
                byte[] body = new byte[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int r = in.read(body, read, contentLength - read);
                    if (r < 0) break;
                    read += r;
                }
                bodyStr = new String(body, 0, read, StandardCharsets.UTF_8);
            }

            if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                sendResponse(out, "200 OK", "text/html; charset=utf-8", loadIndexHtml());
            } else if ("GET".equals(method) && path.startsWith("/i18n/") && path.endsWith(".json")
                    && LocaleHelper.isSupported(path.substring(6, path.length() - 5))) {
                try {
                    sendResponse(out, "200 OK", "application/json; charset=utf-8", readAsset(path.substring(1)));
                } catch (IOException e) {
                    Log.e("N3Control", "Could not load language catalog " + path, e);
                    sendResponse(out, "500 Internal Server Error", "text/plain; charset=utf-8",
                            "Could not load language catalog".getBytes(StandardCharsets.UTF_8));
                }
            } else if ("GET".equals(method) && "/api/status".equals(path)) {
                byte[] json = engine.getStatusJson().toString().getBytes(StandardCharsets.UTF_8);
                sendResponse(out, "200 OK", "application/json; charset=utf-8", json);
            } else if ("POST".equals(method) && "/api/config".equals(path)) {
                JSONObject req = new JSONObject(bodyStr.isEmpty() ? "{}" : bodyStr);
                ConfigStore.Config updated;
                try {
                    updated = engine.updateConfig(req);
                } catch (UncheckedIOException e) {
                    Log.e("N3Control", "Could not persist language configuration", e);
                    sendResponse(out, "500 Internal Server Error", "application/json; charset=utf-8",
                            "{\"ok\":false,\"error\":\"Could not save the language setting\"}"
                                    .getBytes(StandardCharsets.UTF_8));
                    return;
                }
                if (req.has("language")) onLanguageConfigured.run();
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("config", ConfigStore.toJson(updated));
                sendResponse(out, "200 OK", "application/json; charset=utf-8",
                        resp.toString().getBytes(StandardCharsets.UTF_8));
                rebindAsyncIfNeeded(updated.lanAccessEnabled);
            } else if ("POST".equals(method) && "/api/recalculate-curve".equals(path)) {
                JSONObject req = new JSONObject(bodyStr.isEmpty() ? "{}" : bodyStr);
                int desiredLevel = req.optInt("desiredLevel", 6);
                Double overrideLux = req.has("lux") ? req.optDouble("lux", -1.0) : null;
                ConfigStore.Config updated = engine.recalculateCurveForCurrentLight(desiredLevel, overrideLux);
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("config", ConfigStore.toJson(updated));
                sendResponse(out, "200 OK", "application/json; charset=utf-8",
                        resp.toString().getBytes(StandardCharsets.UTF_8));
            } else if ("POST".equals(method) && "/api/calibrate".equals(path)) {
                boolean started = engine.startReflectionCalibration();
                JSONObject resp = new JSONObject();
                resp.put("ok", started);
                sendResponse(out, "200 OK", "application/json; charset=utf-8",
                        resp.toString().getBytes(StandardCharsets.UTF_8));
            } else if ("POST".equals(method) && "/api/calibrate-cancel".equals(path)) {
                engine.cancelCalibration();
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                sendResponse(out, "200 OK", "application/json; charset=utf-8",
                        resp.toString().getBytes(StandardCharsets.UTF_8));
            } else if ("POST".equals(method) && "/api/simulate".equals(path)) {
                JSONObject req = new JSONObject(bodyStr.isEmpty() ? "{}" : bodyStr);
                engine.setSimulateSource(req.optString("mode", "auto"));
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                sendResponse(out, "200 OK", "application/json; charset=utf-8",
                        resp.toString().getBytes(StandardCharsets.UTF_8));
            } else {
                sendResponse(out, "404 Not Found", "text/plain; charset=utf-8",
                        "Not Found".getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        } finally {
            try { sock.close(); } catch (Throwable ignored) {}
        }
    }

    private static String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(128);
        int b;
        boolean gotAny = false;
        while ((b = in.read()) != -1) {
            gotAny = true;
            if (b == '\n') break;
            if (b != '\r') bo.write(b);
            if (bo.size() > 8192) break;
        }
        if (!gotAny && bo.size() == 0) return null;
        return bo.toString("UTF-8");
    }

    private static void sendResponse(OutputStream out, String status, String contentType, byte[] payload) throws Exception {
        String headers = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + payload.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
                + "Access-Control-Allow-Headers: Content-Type\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        if (payload.length > 0) {
            out.write(payload);
        }
        out.flush();
    }
}
