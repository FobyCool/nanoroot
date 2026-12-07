// SPDX-License-Identifier: MIT
package com.example.nanoroot.manager;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Thin wrapper around nanoroot_daemon's line protocol, documented in full at
 * the top of daemon/nanoroot_daemon.c. Every method here opens a fresh
 * connection, sends one request, reads one reply, and closes - the protocol
 * is one-shot-per-connection by design, matching the daemon's accept/handle/
 * close loop.
 *
 * Every call here does blocking I/O - callers must run these off the main
 * thread (both MainActivity's pages and ModuleWebUiActivity's JS bridge
 * already do, see their own comments).
 */
public class NanorootClient {

    private static final String SOCKET_NAME = "nanoroot_daemon";

    public static class Module {
        public String id;
        public boolean enabled;
        public String name;
        public String version;
        public String author;
        public String description;
        public boolean hasWebroot;
    }

    private LocalSocket connect() throws IOException {
        LocalSocket sock = new LocalSocket();
        sock.connect(new LocalSocketAddress(SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT));
        return sock;
    }

    private void sendLine(LocalSocket sock, String line) throws IOException {
        OutputStream os = sock.getOutputStream();
        os.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        os.flush();
    }

    // ---------------- uid allow-list ----------------

    /** Returns null if the daemon couldn't be reached at all. */
    public List<Integer> queryAllowList() {
        try (LocalSocket sock = connect()) {
            sendLine(sock, "LIST");
            List<Integer> result = new ArrayList<>();
            BufferedReader br = reader(sock);
            String line;
            while ((line = br.readLine()) != null && !line.isEmpty()) {
                try {
                    result.add(Integer.parseInt(line.trim()));
                } catch (NumberFormatException ignored) { }
            }
            return result;
        } catch (IOException e) {
            return null;
        }
    }

    public boolean setAllowed(int uid, boolean allowed) {
        return simpleRequest((allowed ? "ADD " : "REMOVE ") + uid);
    }

    // ---------------- modules ----------------

    /** Returns null if the daemon couldn't be reached. */
    public List<Module> listModules() {
        try (LocalSocket sock = connect()) {
            sendLine(sock, "LIST_MODULES");
            List<Module> out = new ArrayList<>();
            BufferedReader br = reader(sock);
            String line;
            while ((line = br.readLine()) != null && !line.isEmpty()) {
                String[] f = line.split("\t", -1);
                if (f.length < 7) continue;
                Module m = new Module();
                m.id = f[0];
                m.enabled = "1".equals(f[1]);
                m.name = f[2];
                m.version = f[3];
                m.author = f[4];
                m.description = f[5];
                m.hasWebroot = "1".equals(f[6]);
                out.add(m);
            }
            return out;
        } catch (IOException e) {
            return null;
        }
    }

    public boolean setModuleEnabled(String id, boolean enabled) {
        return simpleRequest((enabled ? "ENABLE_MODULE " : "DISABLE_MODULE ") + id);
    }

    public boolean removeModule(String id) {
        return simpleRequest("REMOVE_MODULE " + id);
    }

    /** Daemon copies from its own fixed staging-path convention - see its source. */
    public boolean installFromStaging() {
        return simpleRequest("INSTALL_FROM");
    }

    /** Daemon copies <id>/webroot into this app's own private storage. */
    public boolean exportWebroot(String id) {
        return simpleRequest("EXPORT_WEBROOT " + id);
    }

    // ---------------- generic root process spawning (WebUI JS bridge) ----------------

    /** Callback for spawn(); every method may be called from a background thread. */
    public interface SpawnCallback {
        void onStdout(byte[] chunk);
        void onStderr(byte[] chunk);
        void onExit(int code);
        void onError(String message);
    }

    /**
     * Runs argv[0] (PATH-resolved like execvp - no shell, so args with
     * spaces/special characters need no quoting) as root, streaming stdout
     * and stderr chunks to the callback as they actually arrive rather than
     * collecting everything first. Blocks the calling thread until the
     * process exits or the connection fails - call this from a background
     * thread, same as every other method here.
     *
     * env entries are ADDED to the daemon's own environment, not a full
     * replacement - see nanoroot_daemon.c's cmd_spawn() for this known
     * simplification versus Node's child_process env option semantics.
     */
    public void spawn(String[] argv, String cwd, java.util.Map<String, String> env, SpawnCallback cb) {
        try (LocalSocket sock = connect()) {
            byte[] argvBytes = nulJoin(argv);
            byte[] cwdBytes = (cwd != null ? cwd : "").getBytes(StandardCharsets.UTF_8);
            byte[] envBytes = nulJoinEnv(env);

            sendLine(sock, "SPAWN " + argvBytes.length + " " + cwdBytes.length + " " + envBytes.length);
            OutputStream os = sock.getOutputStream();
            os.write(argvBytes);
            os.write(cwdBytes);
            os.write(envBytes);
            os.flush();

            // Same reasoning as the module-protocol note elsewhere: read
            // each header line byte-by-byte off the raw stream so a
            // buffered reader can never swallow bytes that belong to the
            // chunk payload following it.
            InputStream is = sock.getInputStream();
            while (true) {
                String line = readLineRaw(is);
                if (line == null) {
                    cb.onError("connection closed unexpectedly");
                    return;
                }
                if (line.startsWith("OUT ") || line.startsWith("ERR ")) {
                    boolean isOut = line.startsWith("OUT ");
                    int len = Integer.parseInt(line.substring(4).trim());
                    byte[] chunk = new byte[len];
                    int got = 0;
                    while (got < len) {
                        int n = is.read(chunk, got, len - got);
                        if (n < 0) break;
                        got += n;
                    }
                    if (isOut) cb.onStdout(chunk); else cb.onStderr(chunk);
                } else if (line.startsWith("EXIT ")) {
                    cb.onExit(Integer.parseInt(line.substring(5).trim()));
                    return;
                } else {
                    cb.onError("protocol error: " + line);
                    return;
                }
            }
        } catch (IOException | NumberFormatException e) {
            cb.onError(e.getMessage());
        }
    }

    /** Blocking convenience for simple internal uses (e.g. the Settings page's reboot button). */
    public String execBlocking(String... argv) {
        StringBuilder out = new StringBuilder();
        final int[] exitCode = {-1};
        spawn(argv, null, null, new SpawnCallback() {
            @Override public void onStdout(byte[] chunk) { out.append(new String(chunk, StandardCharsets.UTF_8)); }
            @Override public void onStderr(byte[] chunk) { out.append(new String(chunk, StandardCharsets.UTF_8)); }
            @Override public void onExit(int code) { exitCode[0] = code; }
            @Override public void onError(String message) { }
        });
        return out.toString();
    }

    private byte[] nulJoin(String[] parts) {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        for (String p : parts) {
            try {
                bos.write(p.getBytes(StandardCharsets.UTF_8));
                bos.write(0);
            } catch (IOException ignored) { }
        }
        return bos.toByteArray();
    }

    private byte[] nulJoinEnv(java.util.Map<String, String> env) {
        if (env == null) return new byte[0];
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        for (java.util.Map.Entry<String, String> e : env.entrySet()) {
            try {
                bos.write((e.getKey() + "=" + e.getValue()).getBytes(StandardCharsets.UTF_8));
                bos.write(0);
            } catch (IOException ignored) { }
        }
        return bos.toByteArray();
    }

    private String readLineRaw(InputStream is) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = is.read()) != -1) {
            if (c == '\n') return sb.toString();
            sb.append((char) c);
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    // ---------------- shared helpers ----------------

    private boolean simpleRequest(String line) {
        try (LocalSocket sock = connect()) {
            sendLine(sock, line);
            BufferedReader br = reader(sock);
            String resp = br.readLine();
            return resp != null && resp.startsWith("OK");
        } catch (IOException e) {
            return false;
        }
    }

    private BufferedReader reader(LocalSocket sock) throws IOException {
        return new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
    }
}
