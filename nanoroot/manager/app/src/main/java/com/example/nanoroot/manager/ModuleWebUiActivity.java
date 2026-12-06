// SPDX-License-Identifier: MIT
package com.example.nanoroot.manager;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.util.Base64;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Hosts one module's WebUI (its webroot/index.html) in a WebView, exposing
 * a JS API matching the PUBLIC, documented surface of the real `kernelsu`
 * npm package (https://www.npmjs.com/package/kernelsu): exec(), spawn(),
 * fullScreen(), toast() - same function names and behavior, available as
 * both plain globals and under window.kernelsu, for module authors writing
 * fresh WebUI code against nanoroot. This is NOT verified to be binary-
 * compatible with existing pre-bundled KernelSU module WebUI artifacts,
 * which were built against KernelSU's own internal native bridge naming -
 * something this project has no independent insight into. See README.md's
 * Modules section for the full picture, including known simplifications
 * (env is additive not a full replace; output is always decoded as UTF-8
 * text, never a raw Buffer).
 *
 * That exec()/spawn() surface is real, general root access handed to
 * whatever JS the module's webroot/ contains - the same thing a real
 * KernelSU/Magisk module WebUI grants, not a design shortcut specific to
 * this prototype. The one containment this DOES enforce: shouldOverrideUrlLoading
 * refuses to navigate anywhere outside this module's own exported content,
 * so a module can't use its WebUI as a loader for third-party pages that
 * would then also get the bridge. It does not and cannot vet what the
 * module's own shipped JS chooses to do with that access.
 */
public class ModuleWebUiActivity extends Activity {

    public static final String EXTRA_MODULE_ID = "module_id";

    private final NanorootClient client = new NanorootClient();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private WebView webView;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        String moduleId = getIntent().getStringExtra(EXTRA_MODULE_ID);
        if (moduleId == null) {
            finish();
            return;
        }

        webView = new WebView(this);
        setContentView(webView);

        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setAllowFileAccess(true);
        webView.addJavascriptInterface(new Bridge(moduleId), "__nanoroot_native");

        // Matches the destination the daemon's EXPORT_WEBROOT command writes
        // to - see cmd_export_webroot() in daemon/nanoroot_daemon.c. Note:
        // assumes the primary-user data path (/data/data == /data/user/0);
        // this will not resolve correctly under a secondary user/work
        // profile, where the daemon's hardcoded path and this app's actual
        // getFilesDir() can diverge.
        String localRoot = "file://" + getFilesDir() + "/webui_cache/" + moduleId + "/";

        // Injected two ways, deliberately redundant rather than either/or:
        // addDocumentStartJavaScript (when supported) gets the shim in
        // before ANY of the page's own scripts run, which is what a
        // top-level `exec(...)` call needs - but its origin-matching
        // behavior for file:// URLs isn't something this comment is fully
        // certain of, so onPageStarted injection always runs too as a
        // safety net. The shim's own `if (already installed) return` guard
        // at the top makes double-injection harmless either way.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            Set<String> allowedOrigins = new HashSet<>();
            allowedOrigins.add(localRoot);
            WebViewCompat.addDocumentStartJavaScript(webView, KERNELSU_SHIM_JS, allowedOrigins);
        }
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                view.evaluateJavascript(KERNELSU_SHIM_JS, null);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !url.startsWith(localRoot); // allow only this module's own content
            }
        });

        io.execute(() -> {
            boolean ok = client.exportWebroot(moduleId);
            runOnUiThread(() -> {
                if (ok) {
                    webView.loadUrl(localRoot + "index.html");
                } else {
                    Toast.makeText(this, "Couldn't load this module's WebUI", Toast.LENGTH_LONG).show();
                    finish();
                }
            });
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdown();
    }

    private void runJs(String js) {
        runOnUiThread(() -> webView.evaluateJavascript(js, null));
    }

    /**
     * Native half of the bridge. Deliberately low-level and un-ergonomic -
     * KERNELSU_SHIM_JS below is what gives module authors the actual
     * exec()/spawn()/toast()/fullScreen() API; this class only exists to
     * get bytes and events across the JS<->Java boundary.
     */
    private class Bridge {
        private final String moduleId;

        Bridge(String moduleId) {
            this.moduleId = moduleId;
        }

        @JavascriptInterface
        public String moduleId() {
            return moduleId;
        }

        @JavascriptInterface
        public void toast(String message) {
            runOnUiThread(() -> Toast.makeText(ModuleWebUiActivity.this, message, Toast.LENGTH_SHORT).show());
        }

        @JavascriptInterface
        public void fullScreen(boolean enabled) {
            runOnUiThread(() -> applyFullScreen(enabled));
        }

        /**
         * Starts a spawn in the background and returns a handle immediately;
         * stdout/stderr/exit are pushed into the page asynchronously via
         * window.__nanoroot_dispatch, as they actually happen - see
         * KERNELSU_SHIM_JS's spawn() for the JS side of this handshake.
         */
        @JavascriptInterface
        public String spawnStart(String argvJson, String cwd, String envJson) {
            String handle = UUID.randomUUID().toString();
            io.execute(() -> {
                String[] argv = parseJsonStringArray(argvJson);
                Map<String, String> env = parseJsonStringMap(envJson);
                client.spawn(argv, cwd, env, new NanorootClient.SpawnCallback() {
                    @Override
                    public void onStdout(byte[] chunk) {
                        dispatch(handle, "stdout", Base64.encodeToString(chunk, Base64.NO_WRAP));
                    }

                    @Override
                    public void onStderr(byte[] chunk) {
                        dispatch(handle, "stderr", Base64.encodeToString(chunk, Base64.NO_WRAP));
                    }

                    @Override
                    public void onExit(int code) {
                        dispatch(handle, "exit", String.valueOf(code));
                    }

                    @Override
                    public void onError(String message) {
                        dispatch(handle, "error", message != null ? message : "unknown error");
                    }
                });
            });
            return handle;
        }

        private void dispatch(String handle, String kind, String payload) {
            String js = "window.__nanoroot_dispatch("
                + JSONObject.quote(handle) + ","
                + JSONObject.quote(kind) + ","
                + JSONObject.quote(payload) + ")";
            runJs(js);
        }
    }

    private void applyFullScreen(boolean enabled) {
        View decor = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = decor.getWindowInsetsController();
            if (controller == null) return;
            if (enabled) {
                controller.hide(WindowInsets.Type.systemBars());
                controller.setSystemBarsBehavior(
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            } else {
                controller.show(WindowInsets.Type.systemBars());
            }
        } else {
            int flags = enabled
                ? (View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
                : View.SYSTEM_UI_FLAG_VISIBLE;
            decor.setSystemUiVisibility(flags);
        }
    }

    private static String[] parseJsonStringArray(String json) {
        try {
            JSONArray arr = new JSONArray(json);
            String[] out = new String[arr.length()];
            for (int i = 0; i < arr.length(); i++) out[i] = arr.getString(i);
            return out;
        } catch (JSONException e) {
            return new String[0];
        }
    }

    private static Map<String, String> parseJsonStringMap(String json) {
        Map<String, String> out = new HashMap<>();
        try {
            JSONObject obj = new JSONObject(json);
            java.util.Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                out.put(k, obj.getString(k));
            }
        } catch (JSONException ignored) { }
        return out;
    }

    /**
     * Matches https://www.npmjs.com/package/kernelsu's documented API:
     * exec(command, options) -> Promise<{errno, stdout, stderr}>
     * spawn(command, args, options) -> ChildProcess-like {stdout, stderr, on}
     * fullScreen(enabled), toast(message)
     *
     * exec() is implemented as sugar over spawn(['/system/bin/sh','-c',cmd])
     * so it gets real shell semantics (pipes, quoting); spawn() itself never
     * goes through a shell - argv is passed straight to execvp() on the
     * daemon side, so args with spaces/special characters need no escaping.
     *
     * Known simplification versus the real package: stdout/stderr chunks
     * are always decoded as UTF-8 text (never a raw Buffer), and spawn()'s
     * `env` option is additive (merged into the daemon's own environment),
     * not a full replacement.
     */
    private static final String KERNELSU_SHIM_JS = "(function(){"
        + "if (window.__nanoroot_shim_installed) return;"
        + "window.__nanoroot_shim_installed = true;"
        + "var pending = {};"
        + "window.__nanoroot_dispatch = function(handle, kind, payload) {"
        + "  var p = pending[handle]; if (!p) return;"
        + "  if (kind === 'stdout' || kind === 'stderr') {"
        + "    var text = decodeURIComponent(escape(atob(payload)));"
        + "    var list = (kind === 'stdout' ? p.stdoutListeners : p.stderrListeners)['data'] || [];"
        + "    for (var i = 0; i < list.length; i++) list[i](text);"
        + "  } else if (kind === 'exit') {"
        + "    var list = p.listeners['exit'] || [];"
        + "    for (var i = 0; i < list.length; i++) list[i](parseInt(payload, 10));"
        + "    delete pending[handle];"
        + "  } else if (kind === 'error') {"
        + "    var list = p.listeners['error'] || [];"
        + "    for (var i = 0; i < list.length; i++) list[i](new Error(payload));"
        + "    delete pending[handle];"
        + "  }"
        + "};"
        + "function emitter() {"
        + "  var listeners = {};"
        + "  return { on: function(ev, cb) { (listeners[ev] = listeners[ev] || []).push(cb); return this; }, _listeners: listeners };"
        + "}"
        + "function spawn(command, args, options) {"
        + "  args = args || []; options = options || {};"
        + "  var argv = [command].concat(args);"
        + "  var stdoutEm = emitter(), stderrEm = emitter(), procEm = emitter();"
        + "  var handle = window.__nanoroot_native.spawnStart("
        + "    JSON.stringify(argv), options.cwd || '', JSON.stringify(options.env || {}));"
        + "  pending[handle] = { stdoutListeners: stdoutEm._listeners, stderrListeners: stderrEm._listeners, listeners: procEm._listeners };"
        + "  return { stdout: stdoutEm, stderr: stderrEm, on: procEm.on };"
        + "}"
        + "function exec(command, options) {"
        + "  options = options || {};"
        + "  return new Promise(function(resolve) {"
        + "    var stdout = '', stderr = '';"
        + "    var child = spawn('/system/bin/sh', ['-c', command], options);"
        + "    child.stdout.on('data', function(d) { stdout += d; });"
        + "    child.stderr.on('data', function(d) { stderr += d; });"
        + "    child.on('exit', function(code) { resolve({ errno: code, stdout: stdout, stderr: stderr }); });"
        + "    child.on('error', function(err) { resolve({ errno: -1, stdout: stdout, stderr: String(err) }); });"
        + "  });"
        + "}"
        + "function toast(message) { window.__nanoroot_native.toast(String(message)); }"
        + "function fullScreen(enabled) { window.__nanoroot_native.fullScreen(!!enabled); }"
        + "var api = { exec: exec, spawn: spawn, toast: toast, fullScreen: fullScreen };"
        + "window.exec = exec; window.spawn = spawn; window.toast = toast; window.fullScreen = fullScreen;"
        + "window.kernelsu = api;"
        + "})();";
}
