// SPDX-License-Identifier: MIT
package com.example.nanoroot.manager;

import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;

import java.util.List;
import java.util.concurrent.ExecutorService;

class ModulesPage {

    interface Callbacks {
        /** Host should launch a zip-document picker and handle the result. */
        void requestInstall();
        void openWebUi(String moduleId);
    }

    static View build(Context ctx, NanorootClient client, ExecutorService io, Handler ui, Callbacks cb) {
        ScrollView scroll = new ScrollView(ctx);
        LinearLayout col = UiKit.column(ctx);
        scroll.addView(col);

        MaterialButton installBtn = new MaterialButton(ctx);
        installBtn.setText("Install module from zip");
        installBtn.setOnClickListener(v -> cb.requestInstall());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.bottomMargin = UiKit.dp(ctx, 12);
        installBtn.setLayoutParams(btnLp);
        col.addView(installBtn);

        TextView loading = new TextView(ctx);
        loading.setText("Loading modules\u2026");
        loading.setTextColor(0xFFB8B8AE);
        col.addView(loading);

        refresh(ctx, client, io, ui, col, cb);
        return scroll;
    }

    /** Re-queries the daemon and rebuilds everything below the install button (index 0). */
    static void refresh(Context ctx, NanorootClient client, ExecutorService io, Handler ui,
                         LinearLayout col, Callbacks cb) {
        io.execute(() -> {
            List<NanorootClient.Module> modules = client.listModules();
            ui.post(() -> {
                while (col.getChildCount() > 1) col.removeViewAt(1);
                if (modules == null) {
                    Toast.makeText(ctx, "Can't reach nanoroot_daemon", Toast.LENGTH_LONG).show();
                    return;
                }
                if (modules.isEmpty()) {
                    TextView empty = new TextView(ctx);
                    empty.setText("No modules installed yet.");
                    empty.setTextColor(0xFFB8B8AE);
                    col.addView(empty);
                    return;
                }
                for (NanorootClient.Module m : modules) {
                    col.addView(buildModuleCard(ctx, client, io, ui, col, cb, m));
                }
            });
        });
    }

    private static View buildModuleCard(Context ctx, NanorootClient client, ExecutorService io, Handler ui,
                                         LinearLayout col, Callbacks cb, NanorootClient.Module m) {
        MaterialCardView card = new MaterialCardView(ctx);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = UiKit.dp(ctx, 10);
        card.setLayoutParams(cardLp);
        card.setRadius(UiKit.dp(ctx, 16));
        card.setCardElevation(0);
        card.setCardBackgroundColor(ctx.getResources().getColor(
            m.enabled ? R.color.nr_allowed : R.color.nr_surface_variant, ctx.getTheme()));

        LinearLayout outer = new LinearLayout(ctx);
        outer.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(ctx, 16);
        outer.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(ctx);
        title.setText(m.name + "  " + m.version);
        title.setTextSize(17);
        title.setTextColor(Color.parseColor("#ECECE6"));
        outer.addView(title);

        TextView author = new TextView(ctx);
        author.setText("by " + m.author);
        author.setTextSize(13);
        author.setTextColor(Color.parseColor("#B8B8AE"));
        outer.addView(author);

        if (m.description != null && !m.description.isEmpty()) {
            TextView desc = new TextView(ctx);
            desc.setText(m.description);
            desc.setTextSize(14);
            desc.setTextColor(Color.parseColor("#ECECE6"));
            desc.setPadding(0, UiKit.dp(ctx, 8), 0, 0);
            outer.addView(desc);
        }

        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        actions.setPadding(0, UiKit.dp(ctx, 12), 0, 0);

        if (m.hasWebroot) {
            actions.addView(actionText(ctx, "WebUI", v -> cb.openWebUi(m.id)));
        }
        actions.addView(actionText(ctx, m.enabled ? "Disable" : "Enable", v -> {
            io.execute(() -> {
                client.setModuleEnabled(m.id, !m.enabled);
                ui.post(() -> refresh(ctx, client, io, ui, col, cb));
            });
        }));
        actions.addView(actionText(ctx, "Remove", v -> {
            io.execute(() -> {
                client.removeModule(m.id);
                ui.post(() -> {
                    Toast.makeText(ctx, m.name + " will be removed on next boot", Toast.LENGTH_SHORT).show();
                    refresh(ctx, client, io, ui, col, cb);
                });
            });
        }));

        outer.addView(actions);
        card.addView(outer);
        return card;
    }

    private static TextView actionText(Context ctx, String text, View.OnClickListener onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#C8D9B8"));
        tv.setTextSize(14);
        int padH = UiKit.dp(ctx, 10);
        tv.setPadding(padH, 0, padH, 0);
        tv.setOnClickListener(onClick);
        return tv;
    }
}
