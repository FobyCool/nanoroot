// SPDX-License-Identifier: MIT
package com.example.nanoroot.manager;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.activity.ComponentActivity;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.color.DynamicColors;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Hosts the four tabs from the bottom nav (Home / Superuser / Modules /
 * Settings) in a single FrameLayout, swapping content on selection rather
 * than using the Fragment framework - keeps this project dependency-light.
 *
 * Uses ComponentActivity (not plain Activity) specifically because the
 * modern ActivityResultLauncher APIs used for the module-zip picker require
 * it; every other Activity in this app can stay a plain Activity.
 */
public class MainActivity extends ComponentActivity {

    private final NanorootClient client = new NanorootClient();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private FrameLayout content;
    private int currentTab = R.id.nav_home;

    private ActivityResultLauncher<String> pickZipLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Material You: picks up the device's wallpaper-derived palette on
        // Android 12+. On older versions this is a no-op and the static
        // Theme.Nanoroot colors in themes.xml apply instead.
        DynamicColors.applyToActivityIfAvailable(this);

        pickZipLauncher = registerForActivityResult(
            new ActivityResultContracts.GetContent(), this::onZipPicked);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        content = new FrameLayout(this);
        LinearLayout.LayoutParams contentLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(content, contentLp);

        BottomNavigationView nav = new BottomNavigationView(this);
        nav.inflateMenu(R.menu.bottom_nav);
        nav.setOnItemSelectedListener(item -> {
            currentTab = item.getItemId();
            showTab(currentTab);
            return true;
        });
        root.addView(nav, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        showTab(currentTab);
    }

    @Override
    protected void onResume() {
        super.onResume();
        showTab(currentTab); // cheap enough to just re-query on every resume
    }

    private void showTab(int id) {
        content.removeAllViews();
        View page;
        if (id == R.id.nav_superuser) {
            page = SuperuserPage.build(this, client, io, ui);
        } else if (id == R.id.nav_modules) {
            page = ModulesPage.build(this, client, io, ui, modulesCallbacks());
        } else if (id == R.id.nav_settings) {
            page = SettingsPage.build(this, client, io, ui);
        } else {
            page = HomePage.build(this, client, io, ui);
        }
        content.addView(page, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private ModulesPage.Callbacks modulesCallbacks() {
        return new ModulesPage.Callbacks() {
            @Override
            public void requestInstall() {
                pickZipLauncher.launch("application/zip");
            }

            @Override
            public void openWebUi(String moduleId) {
                Intent i = new Intent(MainActivity.this, ModuleWebUiActivity.class);
                i.putExtra(ModuleWebUiActivity.EXTRA_MODULE_ID, moduleId);
                startActivity(i);
            }
        };
    }

    /**
     * Extracts the picked zip into this app's OWN private storage
     * (files/module_staging) - the app can write there freely, no
     * permission issue. The daemon then copies FROM that fixed path as
     * root (see cmd_install_from() in daemon/nanoroot_daemon.c) rather
     * than trusting any path this app could supply.
     */
    private void onZipPicked(Uri uri) {
        if (uri == null) return;
        io.execute(() -> {
            boolean extracted = extractZipToStaging(uri);
            boolean installed = extracted && client.installFromStaging();
            ui.post(() -> {
                Toast.makeText(this, installed ? "Module installed - reboot to apply"
                    : "Install failed", Toast.LENGTH_LONG).show();
                if (currentTab == R.id.nav_modules) {
                    showTab(R.id.nav_modules);
                }
            });
        });
    }

    private boolean extractZipToStaging(Uri uri) {
        File staging = new File(getFilesDir(), "module_staging");
        deleteRecursive(staging);
        if (!staging.mkdirs()) return false;

        try (InputStream in = getContentResolver().openInputStream(uri);
             ZipInputStream zis = new ZipInputStream(in)) {
            ZipEntry entry;
            byte[] buf = new byte[8192];
            while ((entry = zis.getNextEntry()) != null) {
                File out = new File(staging, entry.getName());
                // zip-slip guard: refuse any entry that would land outside staging/
                if (!out.getCanonicalPath().startsWith(staging.getCanonicalPath() + File.separator)
                    && !out.getCanonicalPath().equals(staging.getCanonicalPath())) {
                    continue;
                }
                if (entry.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = zis.read(buf)) > 0) os.write(buf, 0, n);
                }
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        f.delete();
    }
}
