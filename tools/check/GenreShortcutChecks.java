package com.dennis.masterroom.engine;

import com.dennis.masterroom.ui.GenreShortcuts;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import static com.dennis.masterroom.engine.Target.Style.*;

/** Host regression: the UI shortcut must be exactly the corresponding manual blend. */
public final class GenreShortcutChecks {
    private static int checks;
    private static void require(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
        checks++;
    }
    private static double[] moves(Eq.Moves m) {
        return new double[]{m.lowDb, m.lowMidDb, m.presenceDb, m.airDb,
            m.sideAirDb, m.sideLowMidDb, m.sideMidDb, m.monoBelowHz};
    }
    private static void target(Target a, Target b, Listen heard) {
        require(Arrays.equals(a.midDb, b.midDb), "curve");
        require(Arrays.equals(a.sideRelDb, b.sideRelDb), "side curve");
        require(a.name.equals(b.name) && a.commercial == b.commercial &&
            a.measured == b.measured && a.strength() == b.strength() && a.reach() == b.reach(), "policy");
        Target x = a.forSong(heard), y = b.forSong(heard);
        require(Arrays.equals(x.midDb, y.midDb), "source low-end adaptation");
        require(Arrays.equals(moves(Eq.decide(heard, x, x.strength())),
            moves(Eq.decide(heard, y, y.strength()))), "EQ decisions");
    }
    private static Engineer.Options options() {
        Engineer.Options o = new Engineer.Options();
        o.keepSource = true;
        o.restoration = Engineer.Restoration.CONSERVATIVE;
        return o;
    }
    public static void main(String[] args) throws Exception {
        Target.Style[][] components = {
            {EIGHTIES_POP, SYNTH_POP, ALT_ROCK}, {SYNTH_POP, ALT_ROCK, AMBIENT},
            {GRUNGE, ALT_ROCK, SOFT_ROCK}, {POWER_BALLAD, HARD_ROCK, CLASSIC_ROCK},
            {COUNTRY, COUNTRY_ROCK, POP_ROCK}, {BUSH_COUNTRY, CLASSIC_COUNTRY, FOLK}};
        double[][] weights = {{.40,.35,.25},{.60,.25,.15},{.50,.35,.15},
            {.50,.35,.15},{.60,.25,.15},{.55,.35,.10}};
        GenreShortcuts[] list = GenreShortcuts.values();
        require(list.length == components.length, "recipe count");
        Audio audio = AudioIntegrity.song(48000, 8, 42);
        String original = AudioIntegrity.hash(audio);
        Listen heard = Listen.to(audio);
        File dir = Files.createTempDirectory("genre-shortcut-check").toFile();
        Engineer.workDir = dir;
        Engineer.Progress quiet = (s,p)->{};
        int renders = 0;
        for (int i = 0; i < list.length; i++) {
            GenreShortcuts shortcut = list[i];
            GenreBlend manual = new GenreBlend(Arrays.asList(components[i]), weights[i]);
            GenreBlend selection = shortcut.blend();
            // Recreate MainActivity.setGenres and its saved preference round trip.
            GenreBlend chosen = new GenreBlend(selection.styles(), selection.weights());
            GenreBlend saved = GenreBlend.parse(chosen.store());
            require(chosen.store().equals(manual.store()), "exact manual serialization");
            require(saved != null && saved.store().equals(manual.store()), "reload");
            require(GenreShortcuts.matching(saved) == shortcut, "name reload");
            require(GenreShortcuts.selectionLabel(saved).equals(shortcut.label), "label reload");
            double[] edited = chosen.weights(); edited[0] += .01; edited[1] -= .01;
            GenreBlend changed = new GenreBlend(chosen.styles(), edited);
            require(GenreShortcuts.matching(changed) == null, "edited blend loses named label");
            require(GenreShortcuts.selectionLabel(changed).equals(changed.label()), "custom label");
            require(GenreShortcuts.matching(new GenreBlend(Arrays.asList(components[i][1], components[i][0],
                components[i][2]), new double[]{weights[i][1], weights[i][0], weights[i][2]})) == null, "primary change");
            require(shortcut.blend().store().equals(manual.store()), "defensive copy");
            require(shortcut.menuLabel().contains(manual.label()), "visible recipe");
            for (boolean commercial : new boolean[]{false,true}) target(saved.target(commercial), manual.target(commercial), heard);
            // Independent sessions, same actual engine, no Android codec dependency needed for PCM.
            Engineer.Session a = Engineer.prepare(audio.copy(), saved.target(false), -14, options(), quiet);
            Engineer.Session b = Engineer.prepare(audio.copy(), manual.target(false), -14, options(), quiet);
            try {
                Engineer.Recipe[] takes = i == 0 ? new Engineer.Recipe[]{Engineer.Take.CLEAN.recipe(), Engineer.Take.WARM.recipe(),
                    Engineer.Take.PUNCH.recipe(), Engineer.preserve()} : new Engineer.Recipe[]{Engineer.Take.CLEAN.recipe()};
                for (Engineer.Recipe take : takes) {
                    Engineer.Result x = Engineer.master(a, take, -14, quiet);
                    Engineer.Result y = Engineer.master(b, take, -14, quiet);
                    require(Arrays.equals(x.master.l,y.master.l) && Arrays.equals(x.master.r,y.master.r), "float PCM " + shortcut + " " + take.label);
                    require(x.after.loudness.integrated == y.after.loudness.integrated &&
                        x.after.truePeakDb == y.after.truePeakDb && x.ceilingDb == y.ceilingDb, "measurements");
                    require(x.after.truePeakDb <= x.ceilingDb + .05, "ceiling");
                    require(x.master.frames() == audio.frames() && x.master.rate == audio.rate, "format");
                    System.out.printf(java.util.Locale.US,"%s / %s: identical PCM; %.3f LUFS, %.3f dBTP%n",
                        shortcut.label, take.label, x.after.loudness.integrated, x.after.truePeakDb);
                    renders += 2;
                }
            } finally { a.release(); b.release(); }
        }
        for (Target.Style s : Target.Style.values()) {
            GenreBlend single = GenreBlend.single(s);
            require(GenreShortcuts.matching(single) == null, "ordinary genre not renamed");
            require(GenreShortcuts.selectionLabel(single).equals(single.label()), "ordinary label");
            for (boolean commercial : new boolean[]{false,true}) target(single.target(commercial), Target.builtIn(s,commercial), heard);
        }
        require(AudioIntegrity.hash(audio).equals(original), "original unmodified");
        require(GenreShortcuts.matching(null) == null, "null is not a shortcut");
        System.out.println("PASS: " + checks + " assertions, " + renders + " full synthetic engine renders, " +
            Target.Style.values().length + " original genres. Codec diagnostic not covered by host fixture.");
    }
}
