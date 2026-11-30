package com.dennis.masterroom.ui;

import com.dennis.masterroom.engine.Distortion;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.Properties;

/**
 * Session restore checks: old files load, one bad take never loses the others, damaged or half-written
 * files fall back to the last good copy, and loading never throws.
 *   java -cp build/host com.dennis.masterroom.ui.SessionChecks
 */
public final class SessionChecks {
    private static int failed;

    public static void main(String[] a) throws Exception {
        File dir = Files.createTempDirectory("session").toFile();
        File source = touch(new File(dir, "source.wav"));
        File[][] takes = new File[3][];
        for (int t = 0; t < 3; t++) takes[t] = new File[]{touch(new File(dir, "take" + t + "_24bit.wav")), touch(new File(dir, "take" + t + "_16bit_44k.wav"))};
        File store = new File(dir, "masters.properties");

        // 1. A session saved by the previous version (no version number) comes back whole.
        writeOld(store, takes, null);
        RoundStore.Round r = RoundStore.load(store, source);
        check("old session: all four versions back", r != null && r.items.size() == 4 && r.skipped == 0 && r.version == 1);
        check("old session: numbers and report intact", r != null && r.items.get(1).lufs == -9.5 && r.items.get(1).report != null
                && r.items.get(1).report.spots.size() == 1 && r.items.get(1).report.spots.get(0).audible);
        check("old session: song details intact", r != null && r.song.equals("My Song") && r.level == -10 && r.target != null && r.target.length == 3);

        // 2. A take whose file has gone: only that one is missing.
        File keep = takes[1][1];
        File moved = new File(dir, "elsewhere.wav");
        keep.renameTo(moved);
        r = RoundStore.load(store, source);
        check("missing take file: the other three come back", r != null && r.items.size() == 3 && r.skipped == 1);
        check("missing take file: the file was copied aside before any new save", new File(store.getPath() + ".quarantine").isFile());
        moved.renameTo(keep);

        // 3. Malformed numbers in one take.
        writeOld(store, takes, p -> p.setProperty("item.2.numbers", "-9.0,abc,-1.0"));
        r = RoundStore.load(store, source);
        check("malformed numbers: that take skipped, the rest back", r != null && r.items.size() == 3 && r.skipped == 1);
        writeOld(store, takes, p -> p.remove("item.3.mid"));
        r = RoundStore.load(store, source);
        check("missing field: that take skipped, the rest back", r != null && r.items.size() == 3 && r.skipped == 1);
        writeOld(store, takes, p -> p.setProperty("item.1.report", "x,y"));
        r = RoundStore.load(store, source);
        check("damaged distortion detail: the take still comes back, without it", r != null && r.items.size() == 4 && r.items.get(1).report == null);
        writeOld(store, takes, p -> p.setProperty("level", "loud"));
        r = RoundStore.load(store, source);
        check("damaged level: default used, takes back", r != null && r.items.size() == 4 && r.level == -14);

        // 4. The saved copy of the song is gone: the takes still come back.
        writeOld(store, takes, null);
        source.delete();
        r = RoundStore.load(store, source);
        check("deleted source copy: the three takes come back", r != null && r.items.size() == 3);
        touch(source);

        // 5. Save then load: everything survives, with the version number.
        writeOld(store, takes, null);
        RoundStore.Round before = RoundStore.load(store, source);
        RoundStore.save(store, before);
        RoundStore.Round after = RoundStore.load(store, source);
        check("save and load: same takes, version 2", after != null && after.items.size() == 4 && after.version == RoundStore.VERSION
                && after.items.get(3).take.equals("Punch") && after.items.get(3).files[0].equals(takes[2][0]));
        check("save keeps the previous copy as .bak", new File(store.getPath() + ".bak").isFile());

        // 6. A damaged file: the last good copy is used, and nothing throws.
        try (OutputStream o = new FileOutputStream(store)) { o.write("count=\\u12\nitem.0.name=\u0000\u0001garbage".getBytes("ISO-8859-1")); }
        r = RoundStore.load(store, source);
        check("damaged file: the last good copy (.bak) comes back", r != null && r.items.size() == 4);
        try (OutputStream o = new FileOutputStream(store)) { o.write(new byte[]{(byte) 0xFF, (byte) 0xFE, 0, 0, 1, 2, 3}); }
        new File(store.getPath() + ".bak").delete();
        r = RoundStore.load(store, source);
        check("damaged file with no good copy: nothing restored, no crash", r == null);

        // 7. Interrupted save: a half-written .tmp next to a good file changes nothing.
        writeOld(store, takes, null);
        try (OutputStream o = new FileOutputStream(store.getPath() + ".tmp")) { o.write("count=4\nitem.0.na".getBytes()); }
        r = RoundStore.load(store, source);
        check("interrupted save: the good file is used", r != null && r.items.size() == 4);
        // Crash between moving the old copy aside and putting the new one in place.
        store.renameTo(new File(store.getPath() + ".bak"));
        r = RoundStore.load(store, source);
        check("crash mid-swap: the .bak copy is used", r != null && r.items.size() == 4);

        // 8. Nonsense counts are refused rather than looped over.
        writeOld(store, takes, p -> p.setProperty("count", "99999999"));
        new File(store.getPath() + ".bak").delete();
        check("absurd count refused", RoundStore.load(store, source) == null);
        writeOld(store, takes, p -> p.setProperty("count", "-3"));
        check("negative count refused", RoundStore.load(store, source) == null);

        // 8b. Genres: a blended round keeps its genres; an older round (no genres) loads with none recorded.
        writeOld(store, takes, null);
        RoundStore.Round withGenres = RoundStore.load(store, source);
        check("an older session has no genres recorded and still loads", withGenres != null && withGenres.genres.isEmpty());
        withGenres.genres = "COUNTRY=0.7;ROCK=0.3";
        RoundStore.save(store, withGenres);
        check("a blended round keeps its genres and weights", "COUNTRY=0.7;ROCK=0.3".equals(RoundStore.load(store, source).genres));

        // 9. A save that cannot be written says so (the app reports it) and leaves the stored round as it was.
        writeOld(store, takes, null);
        byte[] before9 = java.nio.file.Files.readAllBytes(store.toPath());
        File blocked = new File(store.getPath() + ".tmp");
        blocked.delete();
        blocked.mkdir();
        new File(blocked, "in-the-way").createNewFile();
        boolean threw = false;
        try { RoundStore.save(store, RoundStore.load(store, source)); } catch (java.io.IOException e) { threw = true; }
        check("an unwritable save throws instead of passing quietly", threw);
        check("and the stored round is untouched", java.util.Arrays.equals(before9, java.nio.file.Files.readAllBytes(store.toPath())));
        new File(blocked, "in-the-way").delete();
        blocked.delete();
        RoundStore.save(store, RoundStore.load(store, source));
        check("once the way is clear the same save works", RoundStore.load(store, source).version == RoundStore.VERSION);

        for (File f : dir.listFiles()) f.delete();
        dir.delete();
        System.out.println(failed == 0 ? "SESSION CHECKS PASSED" : "SESSION CHECKS FAILED: " + failed);
        if (failed > 0) System.exit(1);
    }

    interface Change { void apply(Properties p); }

    /** Writes a session exactly as the previous version's storeRound did. */
    private static void writeOld(File store, File[][] takes, Change change) throws Exception {
        Properties p = new Properties();
        p.setProperty("song", "My Song");
        p.setProperty("uri", "content://com.android.providers.downloads.documents/document/42");
        p.setProperty("meta", "3:12  48.0 kHz");
        p.setProperty("label", "Rock -10");
        p.setProperty("sheet", "As it came in: -16.2 LUFS");
        p.setProperty("level", Double.toString(-10.0));
        p.setProperty("count", "4");
        p.setProperty("refs", "NaN,NaN,NaN");
        p.setProperty("target", "1.0,2.0,3.0");
        p.setProperty("flat", "0");
        String[] names = {"Source", "Clean", "Warm", "Punch"};
        for (int n = 0; n < 4; n++) {
            String k = "item." + n + ".";
            p.setProperty(k + "name", names[n]);
            p.setProperty(k + "take", names[n]);
            p.setProperty(k + "numbers", (n == 0 ? -16.2 : -9.5) + ",6.1," + (n == 0 ? -0.3 : -1.0) + ",8.2");
            p.setProperty(k + "mid", "-20.0,-18.0,-17.5");
            p.setProperty(k + "side", "-30.0,-29.0,-28.5");
            p.setProperty(k + "bars", "0.1,0.5,0.9");
            p.setProperty(k + "flags", "false,false");
            p.setProperty(k + "verdict", n == 0 ? "" : "Passed");
            p.setProperty(k + "streaming", "Safe after encoding");
            p.setProperty(k + "notes", "notes");
            if (n > 0) {
                p.setProperty(k + "files", takes[n - 1][0].getPath() + "|" + takes[n - 1][1].getPath());
                p.setProperty(k + "report", "1,0,-3.2");
                p.setProperty(k + "spots", "12.5,12.9,-3.2,true;");
            }
        }
        if (change != null) change.apply(p);
        try (OutputStream o = new FileOutputStream(store)) { p.store(o, null); }
        new File(store.getPath() + ".quarantine").delete();
    }

    private static File touch(File f) throws Exception {
        try (OutputStream o = new FileOutputStream(f)) { o.write(new byte[64]); }
        return f;
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok) failed++;
    }

    static { Distortion.Report unused = null; }
}
