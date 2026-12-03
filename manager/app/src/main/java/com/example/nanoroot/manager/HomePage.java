// SPDX-License-Identifier: MIT
package com.example.nanoroot.manager;

import android.content.Context;
import android.os.Build;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.List;
import java.util.concurrent.ExecutorService;

class HomePage {

    static android.view.View build(Context ctx, NanorootClient client, ExecutorService io, android.os.Handler ui) {
        ScrollView scroll = new ScrollView(ctx);
        LinearLayout col = UiKit.column(ctx);
        scroll.addView(col);

        col.addView(UiKit.row(ctx, "nanoroot", "Checking daemon\u2026", null, false));

        col.addView(UiKit.sectionHeader(ctx, "Version Info"));
        col.addView(UiKit.infoRow(ctx, "Device model", Build.MODEL));
        col.addView(UiKit.infoRow(ctx, "Kernel version", System.getProperty("os.version", "unknown")));
        col.addView(UiKit.infoRow(ctx, "Android version", Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")"));
        col.addView(UiKit.infoRow(ctx, "Manager package", ctx.getPackageName()));

        io.execute(() -> {
            List<Integer> allowed = client.queryAllowList();
            List<NanorootClient.Module> modules = client.listModules();
            boolean reachable = allowed != null;
            String statusText = reachable ? "Working" : "Not reachable";
            String statusSub = reachable
                ? ("Superuser: " + allowed.size() + ", Modules: " + (modules != null ? modules.size() : 0))
                : "nanoroot_daemon isn't responding - is it flashed and running?";

            ui.post(() -> {
                col.removeViewAt(0);
                col.addView(UiKit.row(ctx, statusText, statusSub, null, reachable), 0);
            });
        });

        return scroll;
    }
}
