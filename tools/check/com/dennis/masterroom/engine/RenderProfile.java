package com.dennis.masterroom.engine;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Where a render's time goes: the same steps the phone runs, in the same order, each timed.
 * Engine stages are timed from the progress callback (time until the next step starts); the
 * app's own steps around the engine are timed directly.
 *   java -cp build/host com.dennis.masterroom.engine.RenderProfile [seconds] [takes]
 */
public final class RenderProfile {
    private static final Map<String, Double> total = new LinkedHashMap<>();
    private static String step = null;
    private static long since;

    public static void main(String[] a) throws Exception {
        int seconds = a.length > 0 ? Integer.parseInt(a[0]) : 210;
        int takes = a.length > 1 ? Integer.parseInt(a[1]) : 4;
        File dir = Files.createTempDirectory("profile").toFile();
        Audio song = AudioIntegrity.song(48000, seconds, 31);
        long all = System.nanoTime();

        time("app: write source.wav (24-bit)", () -> Wav.write(new File(dir, "source.wav"), song, 24));
        time("app: Analysis.of(source)", () -> Analysis.of(song));
        Engineer.Progress bar = RenderProfile::at;
        GenreBlend blend = new GenreBlend(Arrays.asList(Target.Style.POP, Target.Style.ELECTRONIC, Target.Style.ROCK), new double[]{0.5, 0.31, 0.19});
        Target target = blend.target(true);
        Engineer.Options options = new Engineer.Options();
        Engineer.Session[] s = {null};
        time("engine: prepare (all)", () -> s[0] = Engineer.prepare(new Audio[]{song.copy()}, target, -14, options, bar));
        close();
        List<Engineer.Take> list = new ArrayList<>(Arrays.asList(Engineer.Take.values()));
        while (list.size() < takes) list.add(Engineer.Take.CLEAN);
        for (int t = 0; t < takes; t++) {
            Engineer.Take take = list.get(t);
            Engineer.Result[] r = {null};
            time("engine: master (all), per take", () -> r[0] = Engineer.master(s[0], take, -14, bar));
            close();
            time("app: Analysis.of(master), per take", () -> Analysis.of(r[0].master));
            File[][] files = {null};
            final String name = "t" + t;
            time("engine: deliver (24-bit + 16-bit 44.1k), per take", () -> files[0] = Engineer.deliver(r[0], dir, name));
            r[0].master = null;
            time("app: read 16-bit back + Listen.to, per take", () -> Listen.to(Wav.read(files[0][1])));
        }
        s[0].release();
        double wall = (System.nanoTime() - all) / 1e9;
        System.out.printf(Locale.US, "%n%d s song at 48 kHz, %d takes: %.1f s in all%n%n", seconds, takes, wall);
        total.entrySet().stream().sorted((x, y) -> Double.compare(y.getValue(), x.getValue()))
                .forEach(e -> System.out.printf(Locale.US, "%7.1f s  %4.1f%%  %s%n", e.getValue(), 100 * e.getValue() / wall, e.getKey()));
        for (File f : dir.listFiles()) f.delete();
        dir.delete();
    }

    interface Job { void run() throws Exception; }

    private static void time(String what, Job j) throws Exception {
        long t0 = System.nanoTime();
        j.run();
        total.merge(what, (System.nanoTime() - t0) / 1e9, Double::sum);
    }

    /** Engine stages: the time from one progress step to the next, summed per step (take names folded together). */
    private static void at(String s, int percent) {
        long now = System.nanoTime();
        if (step != null) total.merge("  stage: " + step, (now - since) / 1e9, Double::sum);
        String k = s.replaceFirst("^(Clean|Warm|Punch|Yours): ", "take: ");
        if (!k.equals(step) || true) { step = k; since = now; }
    }

    private static void close() {
        if (step != null) total.merge("  stage: " + step, (System.nanoTime() - since) / 1e9, Double::sum);
        step = null;
    }
}
