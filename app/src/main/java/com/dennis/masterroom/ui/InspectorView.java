package com.dennis.masterroom.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.dennis.masterroom.engine.Forensics;

/**
 * v0.9.2 Audio Forensics Inspector panel: one expandable section per area, each finding with its measurement, a
 * plain-English meaning, a level badge (Information, Caution, Confirmed defect) and its confidence. Warning colours
 * appear only for findings the inspector itself marks as caution or defect. Read-only: it shows a report, nothing more.
 */
final class InspectorView {
    private InspectorView() {}

    interface Compare { void run(LinearLayout into); }

    static ScrollView build(Context c, Forensics.Report r, Compare compare) {
        ScrollView sv = new ScrollView(c);
        LinearLayout col = new LinearLayout(c); col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Look.dp(14), Look.dp(8), Look.dp(14), Look.dp(12));
        sv.addView(col);
        TextView note = text(c, "Diagnostic and read-only: nothing here changes the audio or the master. Tap a section to open it.", 13, Look.DIM);
        col.addView(note);
        LinearLayout actions = new LinearLayout(c); actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.addView(button(c, "Copy full report", v -> {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Audio Forensics Inspector", r.describe()));
            Toast.makeText(c, "Report copied", Toast.LENGTH_SHORT).show();
        }));
        LinearLayout compareBox = new LinearLayout(c); compareBox.setOrientation(LinearLayout.VERTICAL);
        if (compare != null) actions.addView(button(c, "Compare with takes", v -> { v.setEnabled(false); compare.run(compareBox); }));
        col.addView(actions);
        boolean first = true;
        for (Forensics.Section s : r.sections) { col.addView(section(c, s, first || s.worst() != Forensics.Level.INFO)); first = false; }
        col.addView(compareBox);
        TextView limits = text(c, Forensics.LIMITS, 12, Look.DIM); limits.setPadding(0, Look.dp(14), 0, 0);
        col.addView(limits);
        return sv;
    }

    /** A collapsible section: the header shows the worst level found inside it. */
    static View section(Context c, Forensics.Section s, boolean open) {
        LinearLayout box = new LinearLayout(c); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, Look.dp(10), 0, 0);
        Forensics.Level w = s.worst();
        TextView head = text(c, (open ? "▾ " : "▸ ") + s.title + (w == Forensics.Level.INFO ? "" : "  ·  " + w.label), 17, w == Forensics.Level.INFO ? Look.TEXT : colour(w));
        head.setTypeface(Look.title); head.setPadding(0, Look.dp(6), 0, Look.dp(6));
        LinearLayout body = new LinearLayout(c); body.setOrientation(LinearLayout.VERTICAL);
        body.setVisibility(open ? View.VISIBLE : View.GONE);
        for (Forensics.Item i : s.items) body.addView(item(c, i));
        head.setOnClickListener(v -> {
            boolean show = body.getVisibility() != View.VISIBLE;
            body.setVisibility(show ? View.VISIBLE : View.GONE);
            head.setText((show ? "▾ " : "▸ ") + s.title + (w == Forensics.Level.INFO ? "" : "  ·  " + w.label));
        });
        box.addView(head); box.addView(body);
        return box;
    }

    private static View item(Context c, Forensics.Item i) {
        LinearLayout row = new LinearLayout(c); row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(Look.dp(10), Look.dp(8), Look.dp(10), Look.dp(8));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(Look.PANEL); bg.setCornerRadius(Look.dp(8));
        if (i.level != Forensics.Level.INFO) bg.setStroke(Look.dp(1), colour(i.level));
        row.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Look.dp(6); row.setLayoutParams(lp);
        TextView label = text(c, i.label, 15, Look.TEXT); label.setTypeface(Look.strong);
        row.addView(label);
        TextView value = text(c, i.value, 14, Look.MID); value.setTextIsSelectable(true);
        row.addView(value);
        if (!i.meaning.isEmpty()) row.addView(text(c, i.meaning, 13, Look.DIM));
        row.addView(text(c, i.level.label + (i.confidence == Forensics.Confidence.NONE ? "" : "  ·  " + i.confidence.label + " confidence"), 12,
                i.level == Forensics.Level.INFO ? Look.DIM : colour(i.level)));
        return row;
    }

    private static int colour(Forensics.Level l) { return l == Forensics.Level.DEFECT ? Look.HOT : l == Forensics.Level.CAUTION ? Look.AMBER : Look.DIM; }

    static TextView text(Context c, String s, float sp, int colour) {
        TextView t = new TextView(c); t.setText(s); t.setTextSize(sp); t.setTextColor(colour); t.setTypeface(Look.body);
        t.setPadding(0, Look.dp(2), 0, Look.dp(2));
        return t;
    }

    private static TextView button(Context c, String s, View.OnClickListener l) {
        TextView b = text(c, s, 14, Look.AMBER); b.setTypeface(Look.strong);
        b.setPadding(Look.dp(10), Look.dp(10), Look.dp(16), Look.dp(10)); b.setOnClickListener(l);
        return b;
    }
}
