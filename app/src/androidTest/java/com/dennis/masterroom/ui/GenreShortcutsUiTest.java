package com.dennis.masterroom.ui;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;

import com.dennis.masterroom.engine.GenreBlend;

/** Exercises the actual picker, dialog, no-op cancellation, prefs and ordinary editing. */
public class GenreShortcutsUiTest {
    private final Instrumentation ins = InstrumentationRegistry.getInstrumentation();
    private final Context app = ins.getTargetContext();

    @Test public void shortcutsUseExistingEditableSavedBlend() {
        SharedPreferences prefs = app.getSharedPreferences("choices", Context.MODE_PRIVATE);
        String oldStyle = prefs.getString("style", null), oldBlend = prefs.getString("blend", null);
        Activity a = null;
        try {
            prefs.edit().putString("style","COUNTRY").putString("blend","").commit();
            a = launch();
            View root = a.getWindow().getDecorView();
            openPicker(root);
            assertTrue("cancel shortcut dialog", dialogClick("Cancel"));
            ins.waitForIdleSync();
            assertEquals("COUNTRY", prefs.getString("style", ""));
            assertEquals("", prefs.getString("blend", ""));
            // Cancel keeps the expanded genre list. Select each of the six through the real dialog.
            for (GenreShortcuts shortcut : GenreShortcuts.values()) {
                if (!click(root, "Era and genre starting blends")) {
                    assertTrue(click(root, "Genre"));
                    assertTrue(click(root, "Era and genre starting blends"));
                }
                assertTrue("select " + shortcut.label, dialogClick(shortcut.label));
                ins.waitForIdleSync();
                assertEquals(shortcut.blend().store(), prefs.getString("blend", ""));
                assertEquals(shortcut.blend().primary().name(), prefs.getString("style", ""));
                assertTrue("named selection displayed", has(root, shortcut.label));
            }
            // Reload the last selection using the normal preferences.
            final Activity first = a;
            ins.runOnMainSync(first::finish);
            ins.waitForIdleSync();
            a = launch();
            root = a.getWindow().getDecorView();
            GenreShortcuts last = GenreShortcuts.AUSTRALIAN_COUNTRY;
            assertTrue(has(root, last.label));
            assertTrue(click(root, "More " + last.blend().style(1).label));
            GenreBlend modified = GenreBlend.parse(prefs.getString("blend", ""));
            assertNotNull(modified);
            assertNull("edited weights must no longer match shortcut", GenreShortcuts.matching(modified));
            assertTrue("manual blend title displayed", has(root, modified.label()));
        } finally {
            if (a != null) { final Activity finishing = a; ins.runOnMainSync(finishing::finish); }
            SharedPreferences.Editor edit = prefs.edit();
            if (oldStyle == null) edit.remove("style"); else edit.putString("style",oldStyle);
            if (oldBlend == null) edit.remove("blend"); else edit.putString("blend",oldBlend);
            edit.commit();
        }
    }

    private Activity launch() {
        Activity a = ins.startActivitySync(new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        ins.waitForIdleSync();
        return a;
    }
    private void openPicker(View root) {
        assertTrue(click(root,"Genre"));
        assertTrue(click(root,"Era and genre starting blends"));
    }
    private boolean click(View root, String label) {
        final boolean[] ok = {false};
        ins.runOnMainSync(() -> { View v = find(root,label); if (v != null && v.isClickable()) ok[0] = v.performClick(); });
        ins.waitForIdleSync();
        return ok[0];
    }
    private boolean has(View root, String label) {
        final boolean[] ok = {false};
        ins.runOnMainSync(() -> ok[0] = find(root,label) != null);
        return ok[0];
    }
    private static View find(View v,String text) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (v.getContentDescription() != null && text.contentEquals(v.getContentDescription())) return v;
        if (v instanceof TextView && text.contentEquals(((TextView)v).getText())) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup)v;
            for (int i=0;i<g.getChildCount();i++) {
                View child = find(g.getChildAt(i),text);
                if (child != null) return child;
            }
        }
        return null;
    }
    private boolean dialogClick(String label) {
        long end = SystemClock.uptimeMillis()+5000;
        while (SystemClock.uptimeMillis()<end) {
            AccessibilityNodeInfo root = ins.getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(label)) {
                    CharSequence t = node.getText();
                    if (t == null || !(t.toString().equalsIgnoreCase(label) || t.toString().startsWith(label+"\n"))) continue;
                    AccessibilityNodeInfo cur = node;
                    while (cur != null) {
                        if (cur.isClickable() && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
                        cur = cur.getParent();
                    }
                }
            }
            SystemClock.sleep(100);
        }
        return false;
    }
}
