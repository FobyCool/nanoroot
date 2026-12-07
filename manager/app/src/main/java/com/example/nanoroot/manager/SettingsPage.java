// SPDX-License-Identifier: MIT
package com.example.nanoroot.manager;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import com.google.android.material.button.MaterialButton;

import java.util.concurrent.ExecutorService;

class SettingsPage {

    static View build(Context ctx, NanorootClient client, ExecutorService io, Handler ui) {
        ScrollView scroll = new ScrollView(ctx);
        LinearLayout col = UiKit.column(ctx);
        scroll.addView(col);

        col.addView(UiKit.sectionHeader(ctx, "About"));
        col.addView(UiKit.infoRow(ctx, "nanoroot manager", ctx.getPackageName()));
        col.addView(UiKit.infoRow(ctx, "Note",
            "SELinux is running permissive on this build - a deliberate " +
            "trade-off to let this app talk to the daemon. See the kernel " +
            "source patch README before relying on it day to day."));

        col.addView(UiKit.sectionHeader(ctx, "Danger zone"));
        MaterialButton rebootBtn = new MaterialButton(ctx);
        rebootBtn.setText("Reboot device");
        rebootBtn.setOnClickListener(v -> new AlertDialog.Builder(ctx)
            .setTitle("Reboot now?")
            .setMessage("This asks nanoroot_daemon to reboot the device immediately.")
            .setPositiveButton("Reboot", (d, w) -> io.execute(() -> client.execBlocking("reboot")))
            .setNegativeButton("Cancel", null)
            .show());
        col.addView(rebootBtn);

        return scroll;
    }
}
