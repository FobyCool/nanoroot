// SPDX-License-Identifier: MIT
package com.example.nanoroot.manager;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Hosts one module's WebUI (its webroot/index.html) in a WebView, with a
 * window.nanoroot JS bridge that can run commands as root via the daemon.
 *
 * That bridge is real, general root access handed to whatever JS this page
 * loads - the same thing a KernelSU/Magisk module WebUI grants. The one
 * containment this activity DOES enforce: shouldOverrideUrlLoading refuses
 * to navigate anywhere outside this module's own exported content, so a
 * module can't use its WebUI as a loader for arbitrary external pages that
 * would then also have the bridge. It does NOT (and can't, from here) vet
 * what the module's own shipped JS chooses to do with the bridge - that
 * trust decision is made at module-install time, same as installing any
 * Magisk/KernelSU module.
 */
public class ModuleWebUiActivity extends Activity {

    public static final String EXTRA_MODULE_ID = "module_id";

    private final NanorootClient client = new NanorootClient();
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        String moduleId = getIntent().getStringExtra(EXTRA_MODULE_ID);
        if (moduleId == null) {
            finish();
            return;
        }

        WebView webView = new WebView(this);
        setContentView(webView);

        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setAllowFileAccess(true);
        webView.addJavascriptInterface(new Bridge(moduleId), "nanoroot");

        // Matches the destination the daemon's EXPORT_WEBROOT command writes
        // to - see cmd_export_webroot() in daemon/nanoroot_daemon.c. Note:
        // assumes the primary-user data path (/data/data == /data/user/0);
        // this will not resolve correctly under a secondary user/work
        // profile, where the daemon's hardcoded path and this app's actual
        // getFilesDir() can diverge.
        String localRoot = "file://" + getFilesDir() + "/webui_cache/" + moduleId + "/";

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url.startsWith(localRoot)) {
                    return false; // allow - it's this module's own content
                }
                return true; // block anything else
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

    /** Exposed to the module's WebUI as window.nanoroot. */
    private class Bridge {
        private final String moduleId;

        Bridge(String moduleId) {
            this.moduleId = moduleId;
        }

        @JavascriptInterface
        public String moduleId() {
            return moduleId;
        }

        /**
         * Runs a shell command as root via the daemon and returns its
         * stdout. WebView dispatches @JavascriptInterface calls on a
         * background thread by default, so this blocking call does not
         * freeze the page's UI thread.
         */
        @JavascriptInterface
        public String exec(String command) {
            String out = client.exec(command);
            return out != null ? out : "";
        }
    }
}
