package com.dennis.masterroom.ui;

import com.dennis.masterroom.engine.Distortion;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * The last round of masters, kept on the phone between launches (masters.properties).
 *
 * Saving writes a new file, syncs it to storage and only then swaps it in; the copy it replaces is
 * kept as .bak, so an interrupted save or a damaged file falls back to the last good one. Loading
 * reads each take on its own: one damaged or missing take is skipped and the rest come back, and
 * the file holding it is copied aside (.quarantine) before anything overwrites it. Files from
 * before this format had a version number (version 1) load the same way.
 */
final class RoundStore {
    private RoundStore() {}

    static final int VERSION = 2;
    private static final int MOST_ITEMS = 200;

    /** One version in the comparison, as stored. */
    static final class Entry {
        String name, take, verdict = "", streaming = "", notes = "";
        double lufs, lra, truePeak, punch;
        /** Highest sample (dBFS); NaN when stored by a version before it was kept. */
        double peak = Double.NaN;
        double[] mid, side;
        float[] bars;
        File[] files;
        boolean saved, earlier;
        Distortion.Report report;
    }

    static final class Round {
        String song = "", uri = "", meta = "", label = "", sheet = "";
        /** What the source file is (SourceInfo.store()); empty for older sessions and stems. */
        String source = "";
        /** The genres and weights used (GenreBlend.store()); empty for sessions from before genre blends. */
        String genres = "";
        double level = -14;
        double[] refs = {Double.NaN, Double.NaN, Double.NaN};
        double[] target;
        int flat;
        final List<Entry> items = new ArrayList<>();
        /** Takes in the file that could not be brought back, and why, for the status line. */
        int skipped;
        int version;
    }

    static void save(File file, Round r) throws IOException {
        Properties p = new Properties();
        p.setProperty("version", Integer.toString(VERSION));
        p.setProperty("song", nz(r.song));
        p.setProperty("uri", nz(r.uri));
        p.setProperty("meta", nz(r.meta));
        p.setProperty("label", nz(r.label));
        p.setProperty("sheet", nz(r.sheet));
        p.setProperty("level", Double.toString(r.level));
        p.setProperty("count", Integer.toString(r.items.size()));
        p.setProperty("refs", r.refs[0] + "," + r.refs[1] + "," + r.refs[2]);
        if (r.target != null) p.setProperty("target", csv(r.target));
        p.setProperty("flat", Integer.toString(r.flat));
        p.setProperty("source", nz(r.source));
        p.setProperty("genres", nz(r.genres));
        for (int n = 0; n < r.items.size(); n++) {
            Entry i = r.items.get(n);
            String k = "item." + n + ".";
            p.setProperty(k + "name", nz(i.name));
            p.setProperty(k + "take", nz(i.take));
            p.setProperty(k + "numbers", i.lufs + "," + i.lra + "," + i.truePeak + "," + i.punch);
            if (!Double.isNaN(i.peak)) p.setProperty(k + "peak", Double.toString(i.peak));
            p.setProperty(k + "mid", csv(i.mid));
            p.setProperty(k + "side", csv(i.side));
            StringBuilder bars = new StringBuilder();
            for (float b : i.bars) bars.append(bars.length() == 0 ? "" : ",").append(b);
            p.setProperty(k + "bars", bars.toString());
            p.setProperty(k + "flags", i.saved + "," + i.earlier);
            p.setProperty(k + "verdict", nz(i.verdict));
            p.setProperty(k + "streaming", nz(i.streaming));
            p.setProperty(k + "notes", nz(i.notes));
            if (i.files != null) p.setProperty(k + "files", i.files[0].getPath() + "|" + i.files[1].getPath());
            if (i.report != null) {
                StringBuilder spots = new StringBuilder();
                for (Distortion.Spot s : i.report.spots) spots.append(s.startSeconds).append(',').append(s.endSeconds).append(',').append(s.scoreDb).append(',').append(s.audible).append(';');
                p.setProperty(k + "report", i.report.audible + "," + i.report.borderline + "," + i.report.worstDb);
                p.setProperty(k + "spots", spots.toString());
            }
        }
        File next = new File(file.getPath() + ".tmp"), bak = new File(file.getPath() + ".bak");
        try (FileOutputStream out = new FileOutputStream(next)) {
            p.store(out, null);
            out.flush();
            out.getFD().sync();
        } catch (IOException e) {
            next.delete();
            throw e;
        }
        if (file.exists()) {
            bak.delete();
            if (!file.renameTo(bak)) throw new IOException("Could not keep the previous session");
        }
        if (!next.renameTo(file)) {
            bak.renameTo(file);
            throw new IOException("Could not store the session");
        }
    }

    /**
     * The saved round, or null if there is none worth bringing back. Never changes the stored files,
     * apart from copying a damaged one aside.
     * @param source the saved copy of the song the round was made from
     */
    static Round load(File file, File source) {
        Round r = read(file, source);
        if (r == null || r.items.isEmpty()) {
            Round fallback = read(new File(file.getPath() + ".bak"), source);
            if (fallback != null && !fallback.items.isEmpty()) r = fallback;
        }
        return r == null || r.items.isEmpty() ? null : r;
    }

    private static Round read(File file, File source) {
        if (!file.isFile()) return null;
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(file)) {
            p.load(in);
        } catch (IOException | RuntimeException e) {
            quarantine(file);
            return null;
        }
        Round r = new Round();
        r.version = parseInt(p.getProperty("version"), 1);
        int count = parseInt(p.getProperty("count"), -1);
        if (count < 0 || count > MOST_ITEMS) { quarantine(file); return null; }
        r.song = p.getProperty("song", "");
        r.uri = p.getProperty("uri", "");
        r.meta = p.getProperty("meta", "");
        r.label = p.getProperty("label", "");
        r.sheet = p.getProperty("sheet", "");
        r.source = p.getProperty("source", "");
        r.genres = p.getProperty("genres", "");
        r.level = finite(parseDouble(p.getProperty("level"), -14), -14);
        r.flat = parseInt(p.getProperty("flat"), 0);
        try {
            double[] refs = numbers(p.getProperty("refs", "NaN,NaN,NaN"));
            if (refs.length == 3) r.refs = refs;
        } catch (RuntimeException ignored) { }
        try {
            String target = p.getProperty("target");
            r.target = target == null ? null : numbers(target);
        } catch (RuntimeException e) { r.target = null; }
        boolean sourceThere = source != null && source.isFile();
        for (int n = 0; n < count; n++) {
            try {
                Entry e = entry(p, "item." + n + ".");
                if (e.files == null && !sourceThere) { r.skipped++; continue; }
                if (e.files != null && (!e.files[0].isFile() || !e.files[1].isFile())) { r.skipped++; continue; }
                r.items.add(e);
            } catch (RuntimeException bad) {
                r.skipped++;
            }
        }
        if (r.skipped > 0) quarantine(file);
        return r;
    }

    private static Entry entry(Properties p, String k) {
        Entry i = new Entry();
        i.name = need(p, k + "name");
        i.take = need(p, k + "take");
        double[] v = numbers(need(p, k + "numbers"));
        if (v.length != 4) throw new IllegalArgumentException("numbers");
        i.lufs = v[0]; i.lra = v[1]; i.truePeak = v[2]; i.punch = v[3];
        if (Double.isNaN(i.lufs) || Double.isInfinite(i.lufs) || Double.isNaN(i.truePeak)) throw new IllegalArgumentException("level");
        i.peak = parseDouble(p.getProperty(k + "peak"), Double.NaN);
        i.mid = numbers(need(p, k + "mid"));
        i.side = numbers(need(p, k + "side"));
        if (i.mid.length == 0 || i.mid.length != i.side.length) throw new IllegalArgumentException("bands");
        String[] barText = need(p, k + "bars").split(",");
        i.bars = new float[barText.length];
        for (int b = 0; b < i.bars.length; b++) i.bars[b] = Float.parseFloat(barText[b]);
        String paths = p.getProperty(k + "files");
        if (paths != null) {
            String[] two = paths.split("\\|");
            if (two.length != 2) throw new IllegalArgumentException("files");
            i.files = new File[]{new File(two[0]), new File(two[1])};
        }
        String[] flags = need(p, k + "flags").split(",");
        i.saved = Boolean.parseBoolean(flags[0]);
        i.earlier = flags.length > 1 && Boolean.parseBoolean(flags[1]);
        i.verdict = p.getProperty(k + "verdict", "");
        i.streaming = p.getProperty(k + "streaming", "");
        i.notes = p.getProperty(k + "notes", "");
        String report = p.getProperty(k + "report");
        if (report != null) {
            try {
                double[] r = numbers(report);
                Distortion.Report d = new Distortion.Report();
                d.audible = (int) r[0]; d.borderline = (int) r[1]; d.worstDb = r[2];
                for (String s : p.getProperty(k + "spots", "").split(";")) {
                    if (s.isEmpty()) continue;
                    String[] x = s.split(",");
                    Distortion.Spot spot = new Distortion.Spot();
                    spot.startSeconds = Double.parseDouble(x[0]); spot.endSeconds = Double.parseDouble(x[1]);
                    spot.scoreDb = Double.parseDouble(x[2]); spot.audible = Boolean.parseBoolean(x[3]);
                    d.spots.add(spot);
                }
                i.report = d;
            } catch (RuntimeException damagedReport) {
                // The take itself is fine; only its distortion detail is lost.
                i.report = null;
            }
        }
        return i;
    }

    /** A copy of a file that could not be read in full, kept before a later save replaces it. */
    private static void quarantine(File file) {
        File aside = new File(file.getPath() + ".quarantine");
        try (InputStream in = new FileInputStream(file); FileOutputStream out = new FileOutputStream(aside)) {
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        } catch (IOException ignored) { }
    }

    private static String need(Properties p, String key) {
        String v = p.getProperty(key);
        if (v == null) throw new IllegalArgumentException("missing " + key);
        return v;
    }

    static double[] numbers(String text) {
        if (text == null || text.isEmpty()) return new double[0];
        String[] parts = text.split(",");
        double[] v = new double[parts.length];
        for (int i = 0; i < v.length; i++) v[i] = Double.parseDouble(parts[i]);
        return v;
    }

    static String csv(double[] v) {
        StringBuilder b = new StringBuilder();
        for (double x : v) b.append(b.length() == 0 ? "" : ",").append(x);
        return b.toString();
    }

    private static String nz(String s) { return s == null ? "" : s; }
    private static int parseInt(String s, int dflt) { try { return s == null ? dflt : Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return dflt; } }
    private static double parseDouble(String s, double dflt) { try { return s == null ? dflt : Double.parseDouble(s.trim()); } catch (NumberFormatException e) { return dflt; } }
    private static double finite(double v, double dflt) { return Double.isNaN(v) || Double.isInfinite(v) ? dflt : v; }
}
