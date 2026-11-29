package com.dennis.masterroom.engine;

import java.io.File;
import java.io.PrintStream;
import java.nio.file.Files;
import java.util.Locale;

/**
 * Single-genre preservation: masters the same song with every genre (and Commercial for the
 * research-backed ones), and writes a PCM hash of each master and of its 24-bit file's samples.
 * Run with the old engine and the new one and diff the outputs: any line that differs is a
 * changed master. On an engine with GenreBlend, the target goes through the app's own path
 * (GenreBlend.single(...).target), so that path is what is checked.
 *   java -cp build/host com.dennis.masterroom.engine.GenreIntegrity out.txt
 */
public final class GenreIntegrity {
    public static void main(String[] a) throws Exception {
        PrintStream out = new PrintStream(new java.io.FileOutputStream(a[0]), true, "UTF-8");
        Engineer.Progress quiet = (s, p) -> {};
        File dir = Files.createTempDirectory("genres").toFile();
        Audio song = AudioIntegrity.song(48000, 12, 21);
        java.lang.reflect.Method viaBlend = null;
        try {
            Class<?> blend = Class.forName("com.dennis.masterroom.engine.GenreBlend");
            viaBlend = blend.getMethod("single", Target.Style.class);
        } catch (ClassNotFoundException old) { }
        for (Target.Style s : Target.Style.values()) {
            for (boolean commercial : new boolean[]{false, true}) {
                if (commercial && !s.surveyed()) continue;
                Target t;
                if (viaBlend != null) {
                    Object b = viaBlend.invoke(null, s);
                    t = (Target) b.getClass().getMethod("target", boolean.class).invoke(b, commercial);
                } else {
                    t = Target.builtIn(s, commercial);
                }
                Engineer.Session session = Engineer.prepare(new Audio[]{song.copy()}, t, -14, new Engineer.Options(), quiet);
                Engineer.Result r = Engineer.master(session, Engineer.Take.CLEAN, -14, quiet);
                File[] files = Engineer.deliver(r, dir, s.name());
                Audio delivered = Wav.read(files[0]);
                out.println(String.format(Locale.US, "%s%s %s %.3f LUFS %.3f dBTP master %s 24-bit PCM %s", s.name(), commercial ? " commercial" : "",
                        t.name, r.after.loudness.integrated, r.after.truePeakDb, AudioIntegrity.hash(r.master), AudioIntegrity.hash(delivered)));
                for (File f : files) f.delete();
                session.release();
            }
        }
        dir.delete();
        out.close();
    }
}
