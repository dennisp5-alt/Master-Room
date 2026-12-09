package com.dennis.masterroom.engine;

import java.io.File;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * v0.9.1 real-recording validation kit. For each WAV or FLAC given, renders Preserve (gain only when it fits),
 * Clean and the untouched source, then writes level-matched copies (all at the quietest version's loudness,
 * gain only) under blind letters, with key.txt kept apart, plus export-check.csv for tools/verify_export.py.
 * Usage: ListeningKit <out folder> <asked LUFS> <file>...   Then: python3 tools/verify_export.py <out>/<song>
 */
public final class ListeningKit {
    public static void main(String[] args) throws Exception {
        File out = new File(args[0]); double asked = Double.parseDouble(args[1]);
        Target t = Target.builtIn(Target.Style.values()[0]);
        Engineer.Progress q = (s, p) -> {};
        for (int f = 2; f < args.length; f++) {
            File in = new File(args[f]);
            Audio src;
            if (in.getName().toLowerCase(Locale.US).endsWith(".flac")) {
                try (java.io.InputStream is = new java.io.FileInputStream(in)) { src = Flac.read(is, Long.MAX_VALUE, new Flac.Decoded()); }
            } else src = Wav.read(in);
            String song = in.getName().replaceAll("\\.[^.]+$", "").replaceAll("[^A-Za-z0-9 _-]", "_");
            File dir = new File(out, song); dir.mkdirs();
            Engineer.Options o = new Engineer.Options(); o.keepSource = true;
            Engineer.Session s = Engineer.prepare(src, t, asked, o, q);
            Engineer.Result keep = Engineer.master(s, Engineer.preserve(), asked, q), clean = Engineer.master(s, Engineer.Take.CLEAN, asked, q);
            s.release();
            String[] names = {"Source", "Preserve", "Clean"};
            Audio[] versions = {src, keep.master, clean.master};
            double quietest = Double.MAX_VALUE;
            for (Audio a : versions) quietest = Math.min(quietest, Loudness.measure(a).integrated);
            List<Integer> order = new ArrayList<>(); for (int i = 0; i < 3; i++) order.add(i);
            Collections.shuffle(order, new Random(System.nanoTime()));
            try (PrintWriter key = new PrintWriter(new File(dir, "key.txt")); PrintWriter csv = new PrintWriter(new File(dir, "export-check.csv"))) {
                csv.println("file,format,bits,rate,frames,lufs,true_peak_db,pcm_differences,integrity,ok");
                key.printf(Locale.US, "Level-matched to %.2f LUFS by gain only. Listen first, then open this key.%n", quietest);
                for (int k = 0; k < 3; k++) {
                    int v = order.get(k); String letter = String.valueOf((char) ('A' + k));
                    Audio m = versions[v].gained(quietest - Loudness.measure(versions[v]).integrated);
                    File w = new File(dir, letter + ".wav"); Wav.write(w, m, 24);
                    ExportCheck.Result e = ExportCheck.verify(w, m, 24, m.rate);
                    csv.printf(Locale.US, "%s,%s,%d,%d,%d,%.3f,%.3f,%d,%s,%s%n", e.file, e.format, e.bits, e.rate, e.frames, e.lufs, e.truePeakDb, e.pcmDifferences, e.integrityOk, e.ok());
                    key.printf(Locale.US, "%s = %s%n", letter, names[v]);
                }
                key.println("Preserve: " + keep.notes.get(0));
                key.printf(Locale.US, "Before matching: Source %.2f LUFS %.2f dBTP; Preserve %.2f LUFS %.2f dBTP; Clean %.2f LUFS %.2f dBTP%n",
                        Loudness.measure(src).integrated, Oversample.truePeakDb(src), keep.after.loudness.integrated, keep.after.truePeakDb, clean.after.loudness.integrated, clean.after.truePeakDb);
            }
            System.out.println(song + ": written to " + dir);
        }
    }
}
