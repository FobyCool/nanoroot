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

    // ---------------- generic root exec (WebUI JS bridge) ----------------

    /** Runs `command` as root via the daemon; returns captured stdout, or null on failure. */
    public String exec(String command) {
        try (LocalSocket sock = connect()) {
            byte[] cmdBytes = command.getBytes(StandardCharsets.UTF_8);
            sendLine(sock, "EXEC " + cmdBytes.length);
            OutputStream os = sock.getOutputStream();
            os.write(cmdBytes);
            os.flush();

            // Deliberately NOT a BufferedReader here: a buffered reader can
            // pull raw payload bytes (following the length line) into its
            // own internal buffer while only handing us the line, after
            // which our subsequent raw read() calls below would be missing
            // exactly those bytes. Read the length line byte-by-byte off
            // the raw stream instead, so nothing is consumed past the '\n'.
            InputStream is = sock.getInputStream();
            String lenLine = readLineRaw(is);
            if (lenLine == null) return null;
            int len = Integer.parseInt(lenLine.trim());

            byte[] out = new byte[len];
            int got = 0;
            while (got < len) {
                int n = is.read(out, got, len - got);
                if (n < 0) break;
                got += n;
            }
            return new String(out, 0, got, StandardCharsets.UTF_8);
        } catch (IOException | NumberFormatException e) {
            return null;
        }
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
