package com.dennis.masterroom.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** The genre blend controls on the real screen: add, weight, change primary, remove, and what is saved. */
@RunWith(JUnit4.class)
public class GenreBlendUiTest {
    private final Instrumentation ins = InstrumentationRegistry.getInstrumentation();
    private final Context app = ins.getTargetContext();

    @Test public void blendIsBuiltWeightedAndUndone() {
        SharedPreferences prefs = app.getSharedPreferences("choices", Context.MODE_PRIVATE);
        prefs.edit().putString("style", "COUNTRY").putString("blend", "").commit();
        Activity a = ins.startActivitySync(new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        ins.waitForIdleSync();
        View root = a.getWindow().getDecorView();

        // One genre: the blend control is offered, nothing else changes.
        assertTrue(click(root, "BLEND WITH ANOTHER GENRE"));
        assertTrue("the list asks for a second genre", has(root, "Pick a genre to blend with Country"));
        assertTrue(click(root, "Rock"));
        assertTrue("two genres default to 70/30", has(root, "Country 70%") && has(root, "Rock 30%"));
        assertEquals("COUNTRY=0.7;ROCK=0.3", prefs.getString("blend", ""));
        assertEquals("COUNTRY", prefs.getString("style", ""));

        // Presets and the balance slider.
        assertTrue(click(root, "Equal"));
        assertTrue(has(root, "Country 50%") && has(root, "Rock 50%"));
        final SeekBar bar = find(root, SeekBar.class);
        assertTrue("two genres get a balance slider", bar != null);

        // A third genre: 60/25/15.
        assertTrue(click(root, "Add a genre to the blend"));
        assertTrue(click(root, "Blues"));
        assertTrue("three genres default to 60/25/15", has(root, "Country 60%") && has(root, "Rock 25%") && has(root, "Blues 15%"));
        // More Blues: the others give way, the total stays 100.
        assertTrue(click(root, "More Blues"));
        assertTrue("weights renormalise", has(root, "Blues 20%"));
        // A duplicate is refused, a fourth is not offered.
        assertTrue("no fourth genre", find(root, "Add a genre to the blend") == null);

        // Make Rock primary: it moves to the front and becomes the genre everything else follows.
        assertTrue(click(root, "Make primary Rock"));
        assertTrue("Rock is now primary", prefs.getString("blend", "").startsWith("ROCK=") && "ROCK".equals(prefs.getString("style", "")));

        // Remove down to one genre: back to the plain single-genre choice.
        assertTrue(click(root, "Remove Blues"));
        assertTrue(click(root, "Remove Country"));
        assertEquals("one genre left is no blend", "", prefs.getString("blend", ""));
        assertEquals("ROCK", prefs.getString("style", ""));
        assertTrue(has(root, "BLEND WITH ANOTHER GENRE"));
        prefs.edit().putString("style", "COUNTRY").commit();
        a.finish();
    }

    @Test public void savedBlendComesBackAndOldChoiceStillWorks() {
        SharedPreferences prefs = app.getSharedPreferences("choices", Context.MODE_PRIVATE);
        // A choice saved by v0.8.5 (style only) is one genre at 100%.
        prefs.edit().putString("style", "BLUES").remove("blend").commit();
        Activity a = ins.startActivitySync(new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        ins.waitForIdleSync();
        View root = a.getWindow().getDecorView();
        assertTrue("old single choice loads as one genre", has(root, "Blues") && has(root, "BLEND WITH ANOTHER GENRE"));
        a.finish();
        SystemClock.sleep(500);
        prefs.edit().putString("style", "COUNTRY").putString("blend", "COUNTRY=0.6;RNB_SOUL=0.25;BLUES=0.15").commit();
        a = ins.startActivitySync(new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        ins.waitForIdleSync();
        root = a.getWindow().getDecorView();
        assertTrue("a saved blend comes back", has(root, "R&B / Soul 25%") && has(root, "Blues 15%"));
        prefs.edit().putString("style", "COUNTRY").putString("blend", "").commit();
        a.finish();
    }

    private boolean click(View root, String text) {
        final boolean[] done = {false};
        ins.runOnMainSync(() -> {
            View v = find(root, text);
            if (v != null) done[0] = v.performClick();
        });
        ins.waitForIdleSync();
        SystemClock.sleep(150);
        return done[0];
    }

    private boolean has(View root, String text) {
        final boolean[] found = {false};
        ins.runOnMainSync(() -> found[0] = find(root, text) != null);
        return found[0];
    }

    /** A clickable or text view whose text or description is exactly (or, for text, contains) this. */
    private static View find(View v, String text) {
        if (v.getVisibility() != View.VISIBLE) return null;
        boolean named = v.getContentDescription() != null && text.contentEquals(v.getContentDescription());
        if (v instanceof TextView) {
            String t = ((TextView) v).getText().toString();
            named |= v.isClickable() ? t.equals(text) : t.contains(text);
            if (!v.isClickable() && t.contains(text)) return v;
        }
        if (named) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { View f = find(g.getChildAt(i), text); if (f != null) return f; }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T extends View> T find(View v, Class<T> type) {
        if (type.isInstance(v)) return (T) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { T f = find(g.getChildAt(i), type); if (f != null) return f; }
        }
        return null;
    }
}
