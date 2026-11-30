package com.dennis.masterroom.ui;

import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Properties;

/**
 * Run each method in a fresh process, after the smoke test has left a session behind and the app
 * has been force-stopped (tools/run_smoke.sh does this): that is a process death, as Android does
 * to an app in the background.
 */
@RunWith(JUnit4.class)
public class RestoreTest {
    private final Instrumentation ins = InstrumentationRegistry.getInstrumentation();
    private final Context app = ins.getTargetContext();

    @Test public void comesBackAfterProcessDeath() throws Exception {
        Properties p = new Properties();
        try (FileInputStream in = new FileInputStream(new File(app.getExternalFilesDir(null), "masters.properties"))) { p.load(in); }
        String song = p.getProperty("song");
        Activity a = launch();
        assertTrue("masters come back after the process was killed", waitFor(a, "LEVEL MATCH", 30000));
        // Saves are named from the title box: after a restart it must hold the song's name, not "song".
        final String[] title = {null};
        ins.runOnMainSync(() -> title[0] = titleBox(a.getWindow().getDecorView()));
        assertTrue("title box after restart is '" + title[0] + "', expected '" + song + "'", song != null && song.equals(title[0]));
        a.finish();
    }

    /** The text of the release panel's title box (the first text field), visible or not. */
    private static String titleBox(View v) {
        if (v instanceof android.widget.EditText) return ((TextView) v).getText().toString();
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { String t = titleBox(g.getChildAt(i)); if (t != null) return t; }
        }
        return null;
    }

    @Test public void damagedSessionStillOpens() throws Exception {
        File base = app.getExternalFilesDir(null), store = new File(base, "masters.properties");
        assertTrue("a session was left by the earlier run", store.isFile());
        Properties p = new Properties();
        try (FileInputStream in = new FileInputStream(store)) { p.load(in); }
        int count = Integer.parseInt(p.getProperty("count"));
        assertTrue(count >= 3);
        // One take's file deleted, another take's numbers damaged, the song moved away for good.
        String files = p.getProperty("item.1.files");
        new File(files.split("\\|")[1]).delete();
        p.setProperty("item.2.numbers", "not,numbers,at,all");
        p.setProperty("uri", "content://com.android.externalstorage.documents/document/primary%3AMusic%2Fgone.wav");
        try (FileOutputStream out = new FileOutputStream(store)) { p.store(out, null); }
        new File(store.getPath() + ".bak").delete();

        Activity a = launch();
        assertTrue("the remaining masters still come back", waitFor(a, "LEVEL MATCH", 30000));
        assertTrue("an undamaged take is there", waitFor(a, "Punch", 5000));
        // The status line is on the session screen.
        ins.runOnMainSync(() -> click(a.getWindow().getDecorView(), "Back"));
        assertTrue("it says what could not come back", waitFor(a, "2 takes could not be brought back", 10000));
        assertTrue("it says the song file has gone", waitFor(a, "no longer reachable", 2000));
        a.finish();
    }

    /** Straight after UiSmokeTest#masterThenStop and a force-stop: that round, not an older one. */
    @Test public void roundFinishedJustBeforeDeathComesBack() throws Exception {
        File store = new File(app.getExternalFilesDir(null), "masters.properties");
        Properties p = new Properties();
        try (FileInputStream in = new FileInputStream(store)) { p.load(in); }
        assertTrue("the round on storage is the one just finished, not " + p.getProperty("song"), "Kill_Test".equals(p.getProperty("song")));
        Activity a = launch();
        assertTrue("its takes come back", waitFor(a, "LEVEL MATCH", 30000));
        a.finish();
    }

    private Activity launch() {
        Intent launch = new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity a = ins.startActivitySync(launch);
        ins.waitForIdleSync();
        return a;
    }

    private boolean waitFor(Activity a, String text, long ms) {
        long end = SystemClock.uptimeMillis() + ms;
        while (SystemClock.uptimeMillis() < end) {
            final boolean[] found = {false};
            ins.runOnMainSync(() -> found[0] = has(a.getWindow().getDecorView(), text));
            if (found[0]) return true;
            SystemClock.sleep(250);
        }
        return false;
    }

    private static boolean click(View v, String text) {
        if (v.getVisibility() != View.VISIBLE) return false;
        boolean named = (v instanceof TextView && ((TextView) v).getText().toString().equals(text))
                || (v.getContentDescription() != null && text.contentEquals(v.getContentDescription()));
        if (named && v.isClickable()) return v.performClick();
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) if (click(g.getChildAt(i), text)) return true;
        }
        return false;
    }

    private static boolean has(View v, String text) {
        if (v.getVisibility() != View.VISIBLE) return false;
        if (v instanceof TextView && ((TextView) v).getText().toString().contains(text)) return true;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) if (has(g.getChildAt(i), text)) return true;
        }
        return false;
    }
}
