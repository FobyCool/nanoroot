// SPDX-License-Identifier: MIT
package com.example.nanoroot.manager;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;

class SuperuserPage {

    private static class Row {
        String label;
        String packageName;
        int uid;
        boolean allowed;
    }

    static View build(Context ctx, NanorootClient client, ExecutorService io, Handler ui) {
        ScrollView scroll = new ScrollView(ctx);
        LinearLayout col = UiKit.column(ctx);
        scroll.addView(col);

        TextView loading = new TextView(ctx);
        loading.setText("Loading apps\u2026");
        loading.setTextColor(0xFFB8B8AE);
        col.addView(loading);

        io.execute(() -> {
            List<Row> rows = loadInstalledApps(ctx);
            List<Integer> allowed = client.queryAllowList(); // NanorootClient returns a List, not a Set
            boolean reachable = allowed != null;
            Set<Integer> allowedSafe = reachable ? new HashSet<>(allowed) : new HashSet<>();
            for (Row r : rows) r.allowed = allowedSafe.contains(r.uid);

            ui.post(() -> {
                col.removeAllViews();
                if (!reachable) {
                    Toast.makeText(ctx, "Can't reach nanoroot_daemon", Toast.LENGTH_LONG).show();
                }
                for (Row r : rows) {
                    col.addView(buildRow(ctx, client, io, ui, col, r));
                }
            });
        });

        return scroll;
    }

    private static View buildRow(Context ctx, NanorootClient client, ExecutorService io, Handler ui,
                                  LinearLayout col, Row r) {
        View card = UiKit.row(ctx, r.label, r.packageName + "  (uid " + r.uid + ")",
            r.allowed ? "\u2713 root" : null, r.allowed);
        card.setOnClickListener(v -> {
            boolean newState = !r.allowed;
            v.setEnabled(false);
            io.execute(() -> {
                boolean ok = client.setAllowed(r.uid, newState);
                ui.post(() -> {
                    v.setEnabled(true);
                    if (ok) {
                        r.allowed = newState;
                        int index = col.indexOfChild(card);
                        col.removeViewAt(index);
                        col.addView(buildRow(ctx, client, io, ui, col, r), index);
                    } else {
                        Toast.makeText(ctx, "Request failed", Toast.LENGTH_SHORT).show();
                    }
                });
            });
        });
        return card;
    }

    private static List<Row> loadInstalledApps(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        List<ApplicationInfo> apps = pm.getInstalledApplications(0);
        List<Row> out = new ArrayList<>();
        for (ApplicationInfo ai : apps) {
            if (ai.uid < 10000) continue; // skip core system uids
            Row r = new Row();
            r.label = String.valueOf(pm.getApplicationLabel(ai));
            r.packageName = ai.packageName;
            r.uid = ai.uid;
            out.add(r);
        }
        return out;
    }
}
