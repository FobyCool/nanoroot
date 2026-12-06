// SPDX-License-Identifier: MIT
package com.example.nanoroot.manager;

import android.content.Context;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.card.MaterialCardView;

/** Small, dependency-free builders for the card-row look used across pages. */
class UiKit {

    static int dp(Context ctx, int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
            ctx.getResources().getDisplayMetrics());
    }

    /** A vertical container of cards with consistent spacing, inside a ScrollView-friendly layout. */
    static LinearLayout column(Context ctx) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(ctx, 16);
        col.setPadding(pad, pad, pad, pad);
        return col;
    }

    /** A two-line card row: title + subtitle, optional trailing text, optional highlight tint. */
    static MaterialCardView row(Context ctx, String title, String subtitle, String trailing, boolean highlighted) {
        MaterialCardView card = new MaterialCardView(ctx);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(ctx, 10);
        card.setLayoutParams(cardLp);
        card.setRadius(dp(ctx, 16));
        card.setCardElevation(0);
        card.setCardBackgroundColor(highlighted
            ? ctx.getResources().getColor(R.color.nr_allowed, ctx.getTheme())
            : ctx.getResources().getColor(R.color.nr_surface_variant, ctx.getTheme()));

        LinearLayout inner = new LinearLayout(ctx);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        int pad = dp(ctx, 16);
        inner.setPadding(pad, pad, pad, pad);
        inner.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textsLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        texts.setLayoutParams(textsLp);

        TextView titleView = new TextView(ctx);
        titleView.setText(title);
        titleView.setTextSize(17);
        titleView.setTextColor(Color.parseColor("#ECECE6"));
        texts.addView(titleView);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView subView = new TextView(ctx);
            subView.setText(subtitle);
            subView.setTextSize(13);
            subView.setTextColor(Color.parseColor("#B8B8AE"));
            subView.setPadding(0, dp(ctx, 2), 0, 0);
            texts.addView(subView);
        }

        inner.addView(texts);

        if (trailing != null && !trailing.isEmpty()) {
            TextView trailingView = new TextView(ctx);
            trailingView.setText(trailing);
            trailingView.setTextSize(13);
            trailingView.setTextColor(Color.parseColor("#C8D9B8"));
            inner.addView(trailingView);
        }

        card.addView(inner);
        return card;
    }

    /** A plain info card: label + value, no interaction. Used by the Home/Settings pages. */
    static MaterialCardView infoRow(Context ctx, String label, String value) {
        return row(ctx, label, value, null, false);
    }

    static TextView sectionHeader(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(14);
        tv.setTextColor(Color.parseColor("#B8B8AE"));
        int pad = dp(ctx, 4);
        tv.setPadding(pad, dp(ctx, 12), pad, dp(ctx, 8));
        return tv;
    }
}
