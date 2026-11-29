package dev.pocket.agent;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Outbound HTTP long-poll relay that bridges a remote backend (e.g. OCI) to this phone's
 * local Artemis CommandServer on 127.0.0.1:18889.
 */
final class ArtemisRelay {
    private static final String TAG = "ArtemisRelay";
    private static volatile boolean running = false;
    private static volatile Thread worker;

    private ArtemisRelay() {}

    static synchronized void ensureRunning(Context context) {
        final Context app = context.getApplicationContext();
        if (!AgentApi.hasRemote(app)) {
            stop();
            return;
        }
        MobileAccess.syncToken(app);
        MobileAccess.authorize(true);
        if (running && worker != null && worker.isAlive()) return;
        running = true;
        worker = new Thread(() -> loop(app), "ArtemisRelay");
        worker.setDaemon(true);
        worker.start();
    }

    static synchronized void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
            worker = null;
        }
    }

    private static void loop(Context app) {
        while (running) {
            if (!AgentApi.hasRemote(app)) {
                running = false;
                return;
            }
            String remoteUrl = AgentApi.loadRemoteUrl(app).replaceAll("/+$", "");
            if (remoteUrl.endsWith("/api")) remoteUrl = remoteUrl.substring(0, remoteUrl.length() - 4);
            String remoteToken = AgentApi.loadRemoteToken(app);
            MobileAccess.syncToken(app);
            MobileAccess.authorize(true);

            HttpURLConnection pollConn = null;
            try {
                pollConn = (HttpURLConnection) new URL(remoteUrl + "/api/artemis/poll").openConnection();
                pollConn.setRequestMethod("GET");
                pollConn.setConnectTimeout(10_000);
                pollConn.setReadTimeout(35_000);
                pollConn.setRequestProperty("Authorization", "Bearer " + remoteToken);

                int code = pollConn.getResponseCode();
                if (code == 204) {
                    continue;
                }
                if (code != 200) {
                    Thread.sleep(2000);
                    continue;
                }
                String payloadText = new String(Io.bytes(pollConn.getInputStream()), StandardCharsets.UTF_8);
                JSONObject cmd = new JSONObject(payloadText);
                String id = cmd.optString("id", "");
                String path = cmd.optString("path", "/ping");
                Object bodyObj = cmd.opt("body");
                if (!id.isEmpty()) {
                    if (path.startsWith("/action") || path.startsWith("/snapshot")) {
                        ensureFloatingMascot(app);
                    }
                    forwardAndReply(remoteUrl, remoteToken, id, path, bodyObj);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                Log.w(TAG, "Relay poll error: " + e.getMessage());
                try { Thread.sleep(2500); } catch (InterruptedException ie) { return; }
            } finally {
                if (pollConn != null) pollConn.disconnect();
            }
        }
    }

    private static void ensureFloatingMascot(Context app) {
        try {
            if (!android.provider.Settings.canDrawOverlays(app)) return;
            if (MobileOverlayService.isShowing()) return;
            android.content.Intent intent = new android.content.Intent(app, MobileOverlayService.class);
            intent.putExtra("expand", false);
            app.startForegroundService(intent);
        } catch (Exception e) {
            Log.w(TAG, "Could not auto-start floating mascot: " + e.getMessage());
        }
    }

    private static void forwardAndReply(String remoteUrl, String remoteToken, String id, String path, Object bodyObj) {
        JSONObject reply = new JSONObject();
        try {
            reply.put("id", id);
            HttpURLConnection local = (HttpURLConnection) new URL("http://127.0.0.1:18889" + path).openConnection();
            local.setConnectTimeout(4000);
            local.setReadTimeout(15000);
            local.setRequestProperty("X-Artemis-Token", remoteToken);
            boolean hasBody = bodyObj != null && bodyObj != JSONObject.NULL;
            local.setRequestMethod(hasBody ? "POST" : "GET");
            if (hasBody) {
                local.setDoOutput(true);
                local.setRequestProperty("Content-Type", "application/json");
                try (OutputStream os = local.getOutputStream()) {
                    os.write(bodyObj.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = local.getResponseCode();
            InputStream stream = status >= 400 ? local.getErrorStream() : local.getInputStream();
            String text = stream == null ? "{}" : new String(Io.bytes(stream), StandardCharsets.UTF_8);
            local.disconnect();
            reply.put("status", status);
            try {
                reply.put("data", new JSONTokener(text).nextValue());
            } catch (Exception ignored) {
                reply.put("data", new JSONObject().put("raw", text));
            }
        } catch (Exception e) {
            try {
                reply.put("status", 502);
                reply.put("error", "Local Artemis unreachable on phone: " + e.getMessage());
            } catch (Exception ignored) {}
        }

        HttpURLConnection post = null;
        try {
            post = (HttpURLConnection) new URL(remoteUrl + "/api/artemis/result").openConnection();
            post.setRequestMethod("POST");
            post.setConnectTimeout(10_000);
            post.setReadTimeout(15_000);
            post.setDoOutput(true);
            post.setRequestProperty("Authorization", "Bearer " + remoteToken);
            post.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = post.getOutputStream()) {
                os.write(reply.toString().getBytes(StandardCharsets.UTF_8));
            }
            post.getResponseCode();
        } catch (Exception e) {
            Log.w(TAG, "Failed posting relay result: " + e.getMessage());
        } finally {
            if (post != null) post.disconnect();
        }
    }
}
