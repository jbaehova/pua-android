package dev.pua.server;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/** Accepts clients on an abstract socket and runs their requests one at a time. */
final class Server {

    private final String socketName;
    private final long idleMs;
    private final AtomicInteger clients = new AtomicInteger();
    private final Object lock = new Object();
    // Counted on the clock that keeps running while the phone sleeps: an idle server must not outlive its minute.
    private volatile long lastActivity = SystemClock.elapsedRealtime();
    private volatile boolean shutDown;

    private Automation automation;
    private Displays displays;
    private Rpc rpc;

    Server(String socketName, long idleMs) {
        this.socketName = socketName;
        this.idleMs = idleMs;
    }

    void run() throws Exception {
        LocalServerSocket serverSocket = bind();
        automation = Automation.connect();
        displays = new Displays();
        displays.recover();
        // A server that is told to end (the shell that started it going away) still gives the sound back.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (!shutDown) shutdown();
        }, "pua-shutdown"));
        // Any app that shows up on the agent display is muted, not only the ones opened by name.
        automation.events.onWindow = displays::muteIfOnAgent;
        rpc = new Rpc(automation, displays, this);
        startWatchdog();
        // The host waits for this line before it connects.
        System.out.println("ready " + socketName + " " + Main.VERSION);
        System.out.flush();
        while (!shutDown) {
            LocalSocket socket = serverSocket.accept();
            // Only adb (the shell user) and root may talk to this server. An app on the phone that finds the
            // socket gets nothing.
            int uid = socket.getPeerCredentials().getUid();
            if (uid != 2000 && uid != 0) {
                System.out.println("refused a connection from uid " + uid);
                socket.close();
                continue;
            }
            Thread t = new Thread(() -> serve(socket), "pua-client");
            t.setDaemon(true);
            t.start();
        }
    }

    /**
     * Takes the socket's name, which only one process can have: whoever has it is the one that may mute apps and
     * remove tasks. A recovery that is still running has it for a moment.
     */
    private LocalServerSocket bind() throws Exception {
        for (int attempt = 0; ; attempt++) {
            try {
                return new LocalServerSocket(socketName);
            } catch (java.io.IOException e) {
                if (attempt == 20) throw e;
                SystemClock.sleep(200);
            }
        }
    }

    /** Puts right what a server that was killed left behind. Does nothing while another one is running. */
    void recover() throws Exception {
        LocalServerSocket held;
        try {
            held = new LocalServerSocket(socketName);
        } catch (java.io.IOException e) {
            System.out.println("no recovery: another server is running");
            return;
        }
        System.out.println("recovering after a server that ended early");
        new Displays().recover();
        held.close();
    }

    private void startWatchdog() {
        Thread t = new Thread(() -> {
            while (!shutDown) {
                SystemClock.sleep(1000);
                if (clients.get() == 0 && SystemClock.elapsedRealtime() - lastActivity > idleMs) {
                    exit("idle for " + idleMs + " ms");
                }
            }
        }, "pua-watchdog");
        t.setDaemon(true);
        t.start();
    }

    /** How many connections are open now, the caller's own included. */
    int clients() {
        return clients.get();
    }

    /** Releases everything and ends the process. Safe to call from any thread. */
    void exit(String reason) {
        synchronized (lock) {
            System.out.println("exiting: " + reason);
            shutdown();
            System.out.flush();
            System.exit(0);
        }
    }

    void shutdown() {
        if (shutDown) return;
        shutDown = true;
        try {
            if (rpc != null) rpc.power.release();
        } catch (Throwable t) {
            System.out.println("power release failed: " + t);
        }
        try {
            if (displays != null) displays.releaseAll();
        } catch (Throwable t) {
            System.out.println("release failed: " + t);
        }
        if (automation != null) automation.disconnect();
    }

    private void serve(LocalSocket socket) {
        clients.incrementAndGet();
        lastActivity = SystemClock.elapsedRealtime();
        try (LocalSocket s = socket) {
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            OutputStream out = s.getOutputStream();
            String line;
            while ((line = in.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                JSONObject response;
                Object id = null;
                long t0 = SystemClock.uptimeMillis();
                try {
                    JSONObject request = new JSONObject(line);
                    id = request.opt("id");
                    String method = request.getString("method");
                    JSONObject params = request.optJSONObject("params");
                    if (params == null) params = new JSONObject();
                    Object result;
                    if ("pause".equals(method) || "hello".equals(method) || "policy".equals(method)) {
                        // A pause must not wait behind the batch it is meant to stop, and neither must the
                        // greeting and the limits that a new connection sends before it. These only set or read
                        // a few values, and the limits guard themselves.
                        if ("pause".equals(method)) rpc.pauseNow();
                        if (shutDown) throw new RpcError("shutting_down", "the server is shutting down");
                        result = rpc.call(method, params);
                    } else {
                        synchronized (lock) {
                            if (shutDown) throw new RpcError("shutting_down", "the server is shutting down");
                            result = rpc.call(method, params);
                        }
                    }
                    response = new JSONObject().put("id", id).put("result", result);
                } catch (RpcError e) {
                    response = new JSONObject().put("id", id)
                            .put("error", new JSONObject().put("code", e.code).put("message", e.getMessage()));
                } catch (org.json.JSONException e) {
                    // A missing or mistyped parameter. Say which one, in words an agent can act on.
                    String detail = e.getMessage() == null ? "" : e.getMessage().replace("No value for ", "missing parameter: ");
                    response = new JSONObject().put("id", id)
                            .put("error", new JSONObject().put("code", "bad_request").put("message", detail));
                } catch (Throwable e) {
                    response = new JSONObject().put("id", id)
                            .put("error", new JSONObject().put("code", "internal").put("message", String.valueOf(e)));
                }
                response.put("ms", SystemClock.uptimeMillis() - t0);
                out.write((response.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                lastActivity = SystemClock.elapsedRealtime();
            }
        } catch (Throwable e) {
            System.out.println("client error: " + e);
        } finally {
            clients.decrementAndGet();
            lastActivity = SystemClock.elapsedRealtime();
        }
    }
}
