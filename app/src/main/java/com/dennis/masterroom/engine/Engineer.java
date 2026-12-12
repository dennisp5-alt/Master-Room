package com.dennis.masterroom.engine;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The mastering session. Listens, makes its decisions once, runs the signal path and
 * hands back takes. It does not hold auditions or reject its own work: as in a studio,
 * the final call is made by ear, level-matched, by the person who owns the song.
 */
public final class Engineer {
    public enum Take {
        CLEAN("Clean", "Transparent path: no colour, light compression", 0.5, 0, 0, 0, 30, 1.0, 2.0, 0.6),
        WARM("Warm", "Transformer, tape and valve path, medium compression", 0.8, 0.5, 0.35, 0.5, 30, 1.0, 2.0, 0.6),
        PUNCH("Punch", "Slower attack lets drums through, more of the peaks go to the clipper", 1.0, 0.35, 0.2, 0.2, 45, 0.7, 2.5, 0.7);
        public final String label, about;
        private final double compressDb, valve, iron, tape, attackMs, rides, maxClipDb, clipPortion;
        public Recipe recipe() { return new Recipe(label, about, compressDb, valve, iron, tape, attackMs, rides, maxClipDb, clipPortion); }
        Take(String label, String about, double compressDb, double valve, double iron, double tape, double attackMs, double rides, double maxClipDb, double clipPortion) {
            this.label = label; this.about = about; this.compressDb = compressDb; this.valve = valve; this.iron = iron;
            this.tape = tape; this.attackMs = attackMs; this.rides = rides; this.maxClipDb = maxClipDb; this.clipPortion = clipPortion;
        }
    }

    /** The settings behind one take. */
    public static final class Recipe {
        public final String label, about;
        final double compressDb, valve, iron, tape, attackMs, rides, maxClipDb, clipPortion;
        /** v0.9 Preserve take: minimal intervention (no bus compression, rides, colour, clipper or density). */
        public final boolean preserve;
        /** v0.9: this take was lightened because the source was already mastered. */
        public final boolean protectedTake;
        Recipe(String label, String about, double compressDb, double valve, double iron, double tape, double attackMs, double rides, double maxClipDb, double clipPortion) {
            this(label, about, compressDb, valve, iron, tape, attackMs, rides, maxClipDb, clipPortion, false, false);
        }
        Recipe(String label, String about, double compressDb, double valve, double iron, double tape, double attackMs, double rides, double maxClipDb, double clipPortion,
               boolean preserve, boolean protectedTake) {
            this.label = label; this.about = about; this.compressDb = compressDb; this.valve = valve; this.iron = iron; this.tape = tape;
            this.attackMs = attackMs; this.rides = rides; this.maxClipDb = maxClipDb; this.clipPortion = clipPortion;
            this.preserve = preserve; this.protectedTake = protectedTake;
        }
        /** The settings, for the provenance record. */
        public String settings() {
            return String.format(Locale.US, "compress %.2f dB, valve %.2f, transformer %.2f, tape %.2f, attack %.0f ms, rides %.2f, clip up to %.2f dB (portion %.2f)%s%s",
                    compressDb, valve, iron, tape, attackMs, rides, maxClipDb, clipPortion, preserve ? ", preserve" : "", protectedTake ? ", already-mastered protection" : "");
        }
    }

    /**
     * v0.9 optional Preserve take. Transparency first: the shared EQ and repairs, then only the level the
     * true-peak limiter needs, never more than a light average limit; it stops short of the target rather
     * than squash, and only turns down a song that is already louder than the target. Not one of the
     * default takes, so Clean, Warm and Punch are unchanged.
     */
    public static Recipe preserve() {
        return new Recipe("Preserve", "Minimal intervention: original dynamics kept, no compression, colour, clipping or density",
                0, 0, 0, 0, 30, 0, 0, 0, true, false);
    }

    /** A take made from the settings you keep choosing, in proportion to how often. */
    public static Recipe blend(String label, double clean, double warm, double punch) {
        double t = Math.max(1e-9, clean + warm + punch);
        Recipe a = Take.CLEAN.recipe(), b = Take.WARM.recipe(), c = Take.PUNCH.recipe();
        double x = clean / t, y = warm / t, z = punch / t;
        return new Recipe(label, "Built from the takes you pick most",
                x * a.compressDb + y * b.compressDb + z * c.compressDb, x * a.valve + y * b.valve + z * c.valve,
                x * a.iron + y * b.iron + z * c.iron, x * a.tape + y * b.tape + z * c.tape,
                x * a.attackMs + y * b.attackMs + z * c.attackMs, x * a.rides + y * b.rides + z * c.rides,
                x * a.maxClipDb + y * b.maxClipDb + z * c.maxClipDb, x * a.clipPortion + y * b.clipPortion + z * c.clipPortion);
    }

    public interface Progress { void at(String step, int percent); }

    /** Thrown inside a render when you press Stop. */
    public static final class Stopped extends RuntimeException { }

    private static volatile boolean stop;
    public static void requestStop(boolean on) { stop = on; }
    static void checkStop() { if (stop) throw new Stopped(); }

    /** One line of the session sheet: the song as it left a stage. */
    public static final class Point {
        public final String stage; public final double lufs, lra, truePeak;
        Point(String stage, Audio a) {
            this.stage = stage;
            Loudness.Result r = Loudness.measure(a);
            lufs = r.integrated; lra = r.lra; truePeak = Oversample.truePeakDb(a);
        }
    }

    /** Choices that are not part of the target. */
    public static final class Options {
        /** Resonance control and top-end clean-up. Off leaves those two stages out. */
        public boolean cleanUp = true;
        /** v0.9.4 independent test controls (default on): isolate each restoration processor in tests. */
        public boolean noiseReduction = true, topEndCleanUp = true;
        /** v0.9.4: off by default (see CleanUp.RESONANCE_DEFAULT); on only for testing, optional use or legacy comparison. */
        public boolean resonanceControl = CleanUp.RESONANCE_DEFAULT;
        /** The vocals and the rest were already treated on their own, so the mix is left alone. */
        public boolean fromStems;
        /** What was done to the stems, for the session sheet. */
        public final List<String> stemNotes = new ArrayList<>();
        /**
         * v0.9: when the source is already mastered (see {@link Mastered}), use a lighter hand. Off by default,
         * so a session without it is identical to v0.8.8.
         */
        public boolean protectMastered;
        /** v0.9.1 manual override: protect whatever the detector says. */
        public boolean forceProtect;
        /** v0.9.1: keep the untouched source for the Preserve take's minimal path (costs one temporary file). */
        public boolean keepSource;
        /** v0.9.1 restoration strength. LEGACY is v0.8.8's behaviour, PCM-identical. */
        public Restoration restoration = Restoration.LEGACY;
    }

    /** v0.9.1 restoration strengths for noise, resonance/top-end clean-up, harshness and sibilance. */
    public enum Restoration {
        LEGACY("as in v0.8.8"), OFF("off"), CONSERVATIVE("conservative: high-confidence defects only, half strength"),
        BALANCED("balanced: confidence-gated, normal strength"), INTENSIVE("intensive: lower confidence accepted, stronger");
        public final String words;
        Restoration(String w) { words = w; }
        boolean adaptive() { return this == CONSERVATIVE || this == BALANCED || this == INTENSIVE; }
        double strength() { return this == CONSERVATIVE ? 0.5 : this == INTENSIVE ? 1.25 : this == OFF ? 0 : 1; }
        double threshold() { return this == CONSERVATIVE ? 0.75 : this == INTENSIVE ? 0.35 : 0.55; }
    }

    public static final class Session {
        public Listen before;
        public int sourceFlatPeaks;
        /** What the hiss, whine and hum check found, in plain words. */
        public String noise = "";
        public Target target;
        /** v0.9: the already-mastered check, always measured; protect says whether it changed anything. */
        public Mastered.Finding mastered;
        public boolean protect;
        Eq.Moves moves;
        public final List<String> notes = new ArrayList<>();
        private File prepared;
        private int frames, rate;
        Listen preparedTone;
        /** The shared work waits on storage, as each take needs it only at the start. */
        void keep(Audio a) {
            dropPrepared(); // not release(): the kept source (Preserve) must survive
            try {
                File dir = workDir();
                prepared = File.createTempFile(WORK_PREFIX, WORK_SUFFIX, dir);
                synchronized (LIVE) { LIVE.add(prepared.getAbsoluteFile()); }
                frames = a.frames();
                rate = a.rate;
                a.store(prepared);
            } catch (java.io.IOException e) {
                dropPrepared();
                throw new IllegalStateException("Not enough free storage on this phone", e);
            }
        }
        Audio load() {
            try {
                return Audio.load(prepared, frames, rate);
            } catch (java.io.IOException e) {
                throw new IllegalStateException("The working copy could not be read back", e);
            }
        }
        /** The working copy on storage, for the checks. */
        File preparedFile() { return prepared; }
        /** Frees the working copy once every take is rendered. Safe to call more than once. */
        public void release() {
            dropPrepared();
            dropSource();
        }
        private void dropPrepared() {
            File f = prepared;
            prepared = null;
            if (f == null) return;
            f.delete();
            synchronized (LIVE) { LIVE.remove(f.getAbsoluteFile()); }
        }
        /** v0.9.1: the untouched source on storage, for the Preserve take (only when Options.keepSource). */
        private File source;
        private int sourceFrames;
        void keepSource(Audio a) {
            dropSource();
            try {
                source = File.createTempFile(WORK_PREFIX, WORK_SUFFIX, workDir());
                synchronized (LIVE) { LIVE.add(source.getAbsoluteFile()); }
                sourceFrames = a.frames();
                a.store(source);
            } catch (java.io.IOException e) {
                dropSource();
                throw new IllegalStateException("Not enough free storage on this phone", e);
            }
        }
        boolean hasSource() { return source != null; }
        Audio loadSource() {
            try { return Audio.load(source, sourceFrames, rate); }
            catch (java.io.IOException e) { throw new IllegalStateException("The kept source could not be read back", e); }
        }
        private void dropSource() {
            File f = source; source = null;
            if (f == null) return;
            f.delete();
            synchronized (LIVE) { LIVE.remove(f.getAbsoluteFile()); }
        }
    }

    // Working copies --------------------------------------------------------------------------
    private static final String WORK_PREFIX = "mr-prepared-", WORK_SUFFIX = ".raw";
    /** Working copies of sessions still in use in this process: never cleaned up from under them. */
    private static final java.util.Set<File> LIVE = new java.util.HashSet<>();
    /**
     * Where working copies go. The phone points this at its own cache folder; left unset it is the
     * system temporary folder. Each copy has its own unique name.
     */
    public static volatile File workDir;
    private static final long STALE_MS = 6 * 3600 * 1000L;

    static File workDir() {
        File d = workDir;
        if (d == null) d = new File(System.getProperty("java.io.tmpdir", "."));
        if (!d.isDirectory() && !d.mkdirs() && !d.isDirectory()) throw new IllegalStateException("No working folder: " + d);
        return d;
    }

    /**
     * Removes working copies left behind by a crash or a killed process: only Master Room's own,
     * never one a session in this process still holds, and only once older than olderThanMs.
     * Returns how many were removed.
     */
    public static int cleanStale(long olderThanMs) {
        File[] found = workDir().listFiles((d, n) -> (n.startsWith(WORK_PREFIX) || n.startsWith("prepared")) && n.endsWith(WORK_SUFFIX));
        if (found == null) return 0;
        long now = System.currentTimeMillis();
        int removed = 0;
        for (File f : found) {
            boolean live;
            synchronized (LIVE) { live = LIVE.contains(f.getAbsoluteFile()); }
            if (live || now - f.lastModified() < olderThanMs) continue;
            if (f.delete()) removed++;
        }
        return removed;
    }

    /** How many working copies this process holds now, for the checks. */
    static int liveCopies() { synchronized (LIVE) { return LIVE.size(); } }

    public static final class Result {
        public Recipe take;
        public Audio master;
        public Listen after;
        public double askedLufs, ceilingDb;
        public double clipMaxDb, clippedPercent, limiterMaxDb, limiterMeanDb, over1Percent, over3Percent;
        public double compressMeanDb, compressMaxDb, rideUpDb, rideDownDb;
        public final List<Point> stages = new ArrayList<>();
        public final List<String> notes = new ArrayList<>();
        public double seconds;
        public Distortion.Report distortion;
        public String verdict = "";
        /** v0.9.1: the measured protection outcome for a protected take ("Protection verified…", "Protection limits exceeded…" or "STILL EXCEEDED…"); empty otherwise. */
        public String protection = "";
        public Streaming.Report streaming;
    }

    /** Spotify asks for true peak below -2 dB on masters louder than -14 LUFS. */
    public static double ceilingFor(double lufs) { return lufs > -13.95 ? -2.0 : -1.0; }

    /** Everything every take shares: listening, tone and problem-solving. */
    public static Session prepare(Audio in, Target target, Progress p) {
        return prepare(in, target, -14, p);
    }

    /** @param askedLufs sets how hard kick and bass peaks are held: only loud masters need it */
    public static Session prepare(Audio in, Target target, double askedLufs, Progress p) {
        return prepare(in, target, askedLufs, new Options(), p);
    }

    public static Session prepare(Audio in, Target target, double askedLufs, Options options, Progress p) {
        return prepare(new Audio[]{in.copy()}, target, askedLufs, options, p);
    }

    /** Takes the song out of the holder and works on it directly, so long songs fit in memory. */
    public static Session prepare(Audio[] holder, Target target, double askedLufs, Options options, Progress p) {
        Audio in = holder[0];
        holder[0] = null;
        cleanStale(STALE_MS);
        if (in.seconds() < 5) throw new IllegalArgumentException("That file is too short to master");
        Session s = new Session();
        s.target = target;
        p.at("Listening to the whole song", 2);
        s.before = Listen.to(in);
        if (s.before.loudness.integrated < -60) throw new IllegalArgumentException("That file is silent or nearly silent");
        // A genre blend checks its low end against this song; every other target is used unchanged.
        target = target.forSong(s.before);
        s.target = target;
        // v0.9: measured every time (it only reads the file); it changes the processing only when switched on.
        s.mastered = Mastered.find(s.before, in);
        s.protect = options.forceProtect || (options.protectMastered && s.mastered.mastered);
        if (options.keepSource) s.keepSource(in);
        final double[] sourceBands = options.restoration != Restoration.LEGACY ? Restore.spectrum(in) : null;
        Eq.Moves m = Eq.decide(s.before, target, s.protect ? target.strength() * Mastered.EQ_STRENGTH : target.strength());
        s.moves = m;
        s.notes.add("Tone target: " + target.name);
        if (target.blend != null) s.notes.addAll(target.blend.notes());
        List<String> moves = m.describe();
        s.notes.add(moves.isEmpty() ? "Tone already close to target: no EQ" : "EQ: " + String.join(", ", moves));
        if (s.protect) { s.notes.add(s.mastered.describe() + (options.forceProtect && !s.mastered.mastered ? " — protection forced on by hand" : "")); s.notes.add(Mastered.plan()); }
        if (s.before.cutoffHz < 19000) s.notes.add(String.format(Locale.US, "Source stops near %.1f kHz, so nothing above that was boosted", s.before.cutoffHz / 1000));

        p.at("Checking for clicks and damage", 4);
        int flat = Distortion.flatPeaks(in);
        Repair.Outcome fixed = Repair.apply(in, true);
        in = null;
        if (fixed.clicks + fixed.dropouts > 0 || fixed.startBurst) {
            s.notes.add(String.format(Locale.US, "Repairs: %d click%s, %d dropout%s%s", fixed.clicks, fixed.clicks == 1 ? "" : "s",
                    fixed.dropouts, fixed.dropouts == 1 ? "" : "s", fixed.startBurst ? ", burst removed before the song" : ""));
        } else {
            s.notes.add("Repairs: no clicks or dropouts found");
        }

        if (flat > 0) s.notes.add("Source: " + flat + " flat-topped peaks already in the file. Mastering cannot undo these");
        s.sourceFlatPeaks = flat;
        double limit = target.reach() + 1.0;
        Audio clean = fixed.audio;
        p.at("Cleaning up: listening for hiss and whine", 5);
        Noise.Finding noise = Noise.find(clean);
        Restoration mode = options.cleanUp ? options.restoration : Restoration.OFF;
        if (mode.adaptive()) s.notes.add("Restoration: " + mode.words);
        if (mode.adaptive() && noise.found()) Noise.judge(noise, clean, clean.rate, mode.threshold(), mode.strength());
        if (!CleanUp.LEGACY_NOISE && noise.found()) Noise.restrain(noise, clean);   // v0.9.4: evidence before treatment, every mode
        if (noise.found() && options.cleanUp && options.noiseReduction && !s.protect && mode != Restoration.OFF) {
            Noise.apply(clean, noise);
            s.noise = noise.describe() + String.format(Locale.US, ". Eased by up to %.0f dB in quiet moments", noise.most);
        } else {
            s.noise = noise.describe() + (noise.found() ? (s.protect ? ". Left in: already-mastered protection" : mode == Restoration.OFF && options.cleanUp ? ". Left in: restoration off" : ". Left in, because Clean-up is off") : "");
        }
        if (!noise.uncertain.isEmpty()) s.notes.add("Not treated (uncertain, reported only): " + String.join("; ", noise.uncertain));
        s.notes.add(s.noise);
        if (options.fromStems) {
            s.notes.addAll(options.stemNotes);
        } else if (s.protect) {
            s.notes.add("Resonance control and top-end clean-up: left out (already-mastered protection)");
        } else if (options.cleanUp && mode != Restoration.OFF) {
            p.at("Cleaning up resonances and swirl", 5);
            CleanUp.Outcome c = new CleanUp.Outcome();
            Audio dry = mode.adaptive() ? clean : null;
            clean = CleanUp.apply(clean, c, options.resonanceControl, options.topEndCleanUp);
            String res = options.resonanceControl
                    ? String.format(Locale.US, "Resonance control: up to %.1f dB, active %.0f%% of the song's duration (%.1f%% of band-time).", c.resonanceMaxDb, c.resonancePercent, c.resonanceBandFramePercent)
                    : "Resonance control: off (default; not yet shown to help).";
            s.notes.add(String.format(Locale.US, "%s Top-end clean-up: up to %.1f dB, active %.0f%%", res, c.swirlMaxDb, c.swirlPercent));
            if (dry != null) s.notes.add(Restore.blend(dry, clean, Math.min(1, mode.strength()), mode != Restoration.INTENSIVE));
        } else if (options.cleanUp) {
            s.notes.add("Resonance control and top-end clean-up: off (restoration off)");
        } else {
            s.notes.add("Resonance control and top-end clean-up: off");
        }
        p.at("Finding the verses and choruses", 7);
        Sections.Plan plan = s.protect ? Sections.none() : Sections.find(clean);
        if (plan.active()) s.notes.add(String.format(Locale.US, "Sections: %d found, big ones %.0f%% of the song. Quieter: %s. Bigger: %s. Vocal lift in big sections %+.1f dB",
                plan.sections, plan.bigPercent, moves(plan.quiet), moves(plan.loud), plan.vocalDb));
        else s.notes.add("Sections: no clear difference to work with");
        double[] wanted = intended(m);
        p.at("Linear-phase EQ, mid and side", 8);
        final double lowCut = askedLufs <= -13.5 ? 0.8 : askedLufs <= -11.5 ? 1.5 : 2.5;
        double dyn = mode == Restoration.OFF ? 0 : mode.adaptive() ? mode.strength() : 1;
        Audio out = shape(clean, m, plan, lowCut, options.fromStems || s.protect, s.notes, p, dyn);
        if (sourceBands != null) s.notes.add(Restore.combined(sourceBands, out));
        Listen check = Listen.tone(out);
        for (int pass = 0; pass < 1; pass++) {
            double[] miss = Eq.missing(wanted, s.before.midDb, check.midDb, s.before.cutoffHz);
            if (Math.abs(miss[0]) < 0.3 && Math.abs(miss[1]) < 0.3 && Math.abs(miss[2]) < 0.3 && Math.abs(miss[3]) < 0.3) break;
            m.add(miss[0], miss[1], miss[2], miss[3], limit);
            p.at("Linear-phase EQ, checking the result", 11);
            out = null;
            out = shape(clean, m, plan, lowCut, options.fromStems || s.protect, null, p, dyn);
            check = Listen.tone(out);
        }
        s.notes.add("Applied after checking the result: " + String.join(", ", m.describe()));
        s.keep(out);
        s.preparedTone = check;
        return s;
    }

    private static double[] intended(Eq.Moves m) {
        double[] wanted = new double[31];
        for (int i = 0; i < 31; i++) wanted[i] = m.midDb(Listen.BANDS[i]);
        return wanted;
    }

    /** EQ and the corrective dynamics, from the repaired audio. */
    private static Audio shape(Audio in, Eq.Moves m, Sections.Plan plan, double lowCut, boolean fromStems, List<String> notes, Progress p, double dyn) {
        float[] mid = new float[in.frames()], side = new float[in.frames()];
        for (int i = 0; i < mid.length; i++) { mid[i] = (in.l[i] + in.r[i]) * 0.5f; side[i] = (in.l[i] - in.r[i]) * 0.5f; }
        final double subsonic = 22, mono = m.monoBelowHz;
        FirFilter.Curve midCurve = hz -> Math.pow(10, m.midDb(hz) / 20) * high(hz, subsonic);
        FirFilter.Curve sideCurve = hz -> Math.pow(10, m.sideDb(hz) / 20) * high(hz, subsonic)
                * (mono > 0 ? high(hz, mono) * 0.97 + 0.03 : 1);
        if (plan.active()) {
            mid = Sections.blend(new FirFilter(hz -> midCurve.linear(hz) * Math.pow(10, plan.quiet.midDb(hz) / 20), 16384, in.rate),
                    new FirFilter(hz -> midCurve.linear(hz) * Math.pow(10, (plan.loud.midDb(hz) + Eq.bell(hz, 2500, 0.7, plan.vocalDb)) / 20), 16384, in.rate), mid, in.rate, plan);
            side = Sections.blend(new FirFilter(hz -> sideCurve.linear(hz) * Math.pow(10, plan.quiet.midDb(hz) / 20), 16384, in.rate),
                    new FirFilter(hz -> sideCurve.linear(hz) * Math.pow(10, plan.loud.midDb(hz) / 20), 16384, in.rate), side, in.rate, plan);
        } else {
            mid = new FirFilter(midCurve, 16384, in.rate).apply(mid);
            side = new FirFilter(sideCurve, 16384, in.rate).apply(side);
        }

        p.at("Taming harsh and boomy moments", 14);
        DynamicBand.Outcome harsh = fromStems || dyn <= 0 ? null : DynamicBand.apply(mid, in.rate, DynamicBand.scaled(DynamicBand.harshness(), dyn));
        DynamicBand.Outcome sib = fromStems || dyn <= 0 ? null : DynamicBand.apply(mid, in.rate, DynamicBand.scaled(DynamicBand.sibilance(), dyn));
        DynamicBand.Outcome low = DynamicBand.apply(mid, in.rate, new DynamicBand.Settings("Low end", 0, 130, 3.0, 0.5, lowCut, -14, false));
        if (notes != null && (fromStems || harsh == null)) notes.add(String.format(Locale.US, "%sKick and bass peaks: up to %.1f dB on %.1f%%",
                fromStems ? "" : "Harshness and sibilance: off (restoration off). ", low.maxCutDb, low.activePercent));
        else if (notes != null) notes.add(String.format(Locale.US, "Harshness: up to %.1f dB on %.1f%% of the song. Sibilance: up to %.1f dB on %.1f%%. Kick and bass peaks: up to %.1f dB on %.1f%%",
                harsh.maxCutDb, harsh.activePercent, sib.maxCutDb, sib.activePercent, low.maxCutDb, low.activePercent));
        // Left and right take over the mid and side arrays, so no third copy is needed.
        for (int i = 0; i < mid.length; i++) {
            float centre = mid[i], edge = side[i];
            mid[i] = centre + edge;
            side[i] = centre - edge;
        }
        return new Audio(mid, side, in.rate);
    }

    private static double high(double hz, double fc) {
        if (hz <= 0) return 0;
        double r = fc / hz;
        return 1 / Math.sqrt(1 + r * r * r * r);
    }

    public static Result master(Session s, Take take, double askedLufs, Progress p) {
        return master(s, take.recipe(), askedLufs, p);
    }

    public static Result master(Session s, Recipe asked, double askedLufs, Progress p) {
        final Recipe take = s.protect && !asked.preserve && !asked.protectedTake ? Mastered.protect(asked) : asked;
        final boolean light = take.preserve || take.protectedTake;
        long t0 = System.nanoTime();
        Result r = new Result();
        r.take = take; r.askedLufs = askedLufs;
        r.ceilingDb = ceilingFor(askedLufs);
        boolean fromSource = take.preserve && s.hasSource();
        Audio a = fromSource ? s.loadSource() : s.load();
        if (fromSource) {
            Result g = gainOnly(a, take, askedLufs, t0);
            if (g != null) return g;
            r.notes.add("Preserve from the untouched source: gain alone would pass the ceiling, so the true-peak limiter is used (at most "
                    + Mastered.MOST_LIMITING_DB + " dB average; it stops short rather than limit harder)");
        }
        r.stages.add(new Point("EQ and problem solving", a));

        p.at(take.label + ": riding sections", 20);
        Loudness.Result shape = Loudness.measure(a);
        // Only a song that really swings needs evening out; most need their shape kept.
        double even = take.rides * Math.max(0, Math.min(1, (shape.lra - 8) / 4));
        if (!light) {
            Rides.Outcome rides = Rides.apply(a, shape, even);
            r.rideUpDb = rides.upDb; r.rideDownDb = rides.downDb;
        }

        // The level budget: what the clipper and limiter should not be asked to carry
        // goes to the compressor, as an engineer would lean on the bus compressor harder.
        double needed = askedLufs - Loudness.measure(a).integrated + robustPeak(a) - r.ceilingDb;
        double spare = needed - take.maxClipDb - 3.0;
        double compress = light ? take.compressDb : Math.min(2.5, take.compressDb + Math.max(0, spare) * 0.4);
        // Records that hit harder than this will end up get a lighter hand, denser ones a firmer one.
        double aim = s.target.punchDb - (Listen.punch(a) - 1.0);
        if (!Double.isNaN(aim) && !light) {
            compress = Math.max(0, Math.min(2.5, compress * Math.max(0.5, Math.min(1.5, 1 - aim * 0.25))));
            r.notes.add(String.format(Locale.US, "Punch: bus compressor set to %.1f dB to suit your records", compress));
        }
        double cap = 2.0 + compress;
        p.at(take.label + ": bus compressor", 28);
        if (!take.preserve) {
            VariMu.Outcome vm = VariMu.apply(a, compress, cap, take.attackMs, 180, 1400);
            r.compressMeanDb = vm.meanDb; r.compressMaxDb = vm.maxDb;
        }
        r.stages.add(new Point("Rides and bus compressor", a));

        if (take.valve > 0 || take.iron > 0 || take.tape > 0) {
            p.at(take.label + ": analog colour", 40);
            final double op = -18 - Loudness.measure(a).integrated; // 0 VU = -18 dBFS
            final Audio src = a;
            a = Oversample.run4x(src, rate -> new Tone(rate, op, take.valve, take.iron, take.tape));
            r.stages.add(new Point("Analog colour", a));
        }

        // The check below still compares against the audio from before this stage.
        Audio beforeDensity = a;
        double density = light ? 0 : densityFor(askedLufs);
        if (density > 0) {
            p.at(take.label + ": adding density", 52);
            a = Density.apply(a, density);
            r.stages.add(new Point("Density", a));
            r.notes.add(String.format(Locale.US, "Density: top %.1f dB softened band by band", density));
        }

        p.at(take.label + ": finding the level", 60);
        Audio pre = a;
        a = null;
        double robust = robustPeak(pre);
        Loudness.Result preLoud = Loudness.measure(pre);
        Level level = search(pre, preLoud, askedLufs, r.ceilingDb, robust, take);
        double gain = level.gain;
        // v0.9: a light take never turns an already louder song up to meet the target, and never pushes past it.
        if (light && preLoud.integrated > askedLufs) { gain = Math.min(gain, askedLufs - preLoud.integrated); level.most = Math.min(level.most, gain); }
        // The compressor, colour and clipper can all take low end away. Check, then put back.
        p.at(take.label + ": checking the low end", 66);
        Listen quick = Listen.tone(render(pre, preLoud, gain, robust, r.ceilingDb, take, false).audio);
        double[] noChange = new double[31];
        double[] miss = Eq.missing(noChange, s.preparedTone.midDb, quick.midDb, s.before.cutoffHz);
        double lowFix = Math.max(-1.2, Math.min(1.2, miss[0])), midFix = Math.max(-1.0, Math.min(1.0, miss[1]));
        if (!take.preserve && (Math.abs(lowFix) >= 0.3 || Math.abs(midFix) >= 0.3)) {
            Eq.Moves fix = new Eq.Moves();
            fix.lowDb = lowFix; fix.lowMidDb = midFix;
            FirFilter.Curve curve = hz -> Math.pow(10, fix.midDb(hz) / 20);
            FirFilter f = new FirFilter(curve, 16384, pre.rate);
            pre = new Audio(f.apply(pre.l), f.apply(pre.r), pre.rate);
            beforeDensity = density > 0 ? new Audio(f.apply(beforeDensity.l), f.apply(beforeDensity.r), pre.rate) : pre;
            r.notes.add(String.format(Locale.US, "Low end put back after the chain: %+.1f dB lows, %+.1f dB low mids", lowFix, midFix));
            preLoud = Loudness.measure(pre);
            robust = robustPeak(pre);
            level = search(pre, preLoud, askedLufs, r.ceilingDb, robust, take);
            gain = level.gain;
            if (light && preLoud.integrated > askedLufs) { gain = Math.min(gain, askedLufs - preLoud.integrated); level.most = Math.min(level.most, gain); }
        }
        double usedCeiling = r.ceilingDb - 0.05;
        Rendered best = null;
        double lastGain = 0, lastGot = 0;
        for (int attempt = 0; attempt < 4; attempt++) {
            p.at(take.label + ": clipper and limiter", 70 + attempt * 6);
            best = null;
            Rendered now = render(pre, preLoud, gain, robust, usedCeiling, take, true);
            double tp = Oversample.truePeakDb(now.audio);
            best = now;
            double err = askedLufs - now.lufs;
            boolean peakOk = tp <= r.ceilingDb;
            if (peakOk && Math.abs(err) <= 0.08) break;
            if (!peakOk) usedCeiling -= tp - r.ceilingDb + 0.02;
            double slope = attempt == 0 ? 0.6 : Math.max(0.15, Math.min(1, (now.lufs - lastGot) / Math.max(1e-3, gain - lastGain)));
            lastGain = gain; lastGot = now.lufs;
            gain = Math.min(level.most, gain + Math.max(-2, Math.min(2, err / slope)));
        }
        Rendered[] held = {best};
        best = null;
        best = cleanUp(held, pre, beforeDensity, preLoud, gain, level.most, robust, usedCeiling, askedLufs, take, r, p);
        Audio master = best.audio;
        Repair.edges(master);
        double over = Oversample.truePeakDb(master) - r.ceilingDb;
        if (over > 0) master = master.gained(-over - 0.005);
        Stack.Stats st = best.stats;
        r.clipMaxDb = st.clipMaxDb; r.clippedPercent = st.clippedPercent();
        r.limiterMaxDb = st.limiterMaxDb; r.limiterMeanDb = st.limiterMeanDb();
        r.over1Percent = st.over1Percent(); r.over3Percent = st.over3Percent();
        r.master = master;
        r.stages.add(new Point("Clipper and limiter", master));
        p.at(take.label + ": checking the master", 96);
        r.after = Listen.to(master);
        if (take.preserve) r.notes.add("Preserve: no rides, bus compression, colour, clipping or density; level from the true-peak limiter only");
        else if (take.protectedTake) {
            r.notes.add("Already-mastered protection: " + take.settings());
            r.protection = Mastered.verify(r);
            if (take.about.endsWith("second, lighter pass") && !Mastered.exceeded(r).isEmpty()) {
                r.protection = "STILL EXCEEDED after the lighter second pass: " + r.protection + ". Listen before using this take; Preserve may suit this song better";
                r.verdict = (r.verdict == null || r.verdict.isEmpty() ? "" : r.verdict + ". ") + "Protection limits still exceeded";
            }
            r.notes.add(r.protection);
        }
        r.notes.add(String.format(Locale.US, "Rides: up %.1f, down %.1f dB. Bus compressor: %.1f dB average, %.1f dB most", r.rideUpDb, r.rideDownDb, r.compressMeanDb, r.compressMaxDb));
        r.notes.add(String.format(Locale.US, "Clipper: %.1f dB on %.2f%% of the song. Limiter: %.2f dB average, %.1f dB most, over 1 dB %.1f%%, over 3 dB %.1f%%",
                r.clipMaxDb, r.clippedPercent, r.limiterMeanDb, r.limiterMaxDb, r.over1Percent, r.over3Percent));
        if (r.limiterMeanDb > 1.5 || r.over3Percent > 10)
            r.notes.add("This level is heavy work for this song. Compare it with a quieter version by ear");
        if (Math.abs(r.after.loudness.integrated - askedLufs) > 0.15)
            r.notes.add(String.format(Locale.US, "Asked for %.1f LUFS, stopped at %.1f to stay clean", askedLufs, r.after.loudness.integrated));
        // v0.9.1: a protected take must stay within the limits as MEASURED; one lighter second pass if it did not.
        if (take.protectedTake && !take.about.endsWith("second, lighter pass") && !Mastered.exceeded(r).isEmpty()) {
            String first = Mastered.verify(r);
            r.master = null; master = null;
            Result again = master(s, Mastered.lighter(take), askedLufs, p);
            again.notes.add(0, "First pass: " + first + ". Rendered again lighter");
            return again;
        }
        p.at(take.label + ": checking for streaming", 98);
        r.streaming = Streaming.check(master);
        r.notes.add("Streaming check: " + r.streaming.verdict());
        r.seconds = (System.nanoTime() - t0) / 1e9;
        return r;
    }

    /** v0.9.1: the most loudness Preserve gives up to avoid limiting, and the true-peak margin left for rounding and quantisation. */
    static final double GAIN_ONLY_SHORT_LU = 1.0, GAIN_ONLY_MARGIN_DB = 0.1;

    /**
     * v0.9.1 Preserve's first candidate: the untouched source, a DC fix only if there is an offset, then one gain.
     * Taken when that gain reaches the target under the ceiling (with a margin), or falls short by at most 1 LU:
     * slightly quieter is preferred to limiting. Returns null when limiting would be needed. In place on a.
     */
    static Result gainOnly(Audio a, Recipe take, double askedLufs, long t0) {
        Result r = new Result();
        r.take = take; r.askedLufs = askedLufs; r.ceilingDb = ceilingFor(askedLufs);
        double dcL = 0, dcR = 0;
        for (int i = 0; i < a.frames(); i++) { dcL += a.l[i]; dcR += a.r[i]; }
        dcL /= Math.max(1, a.frames()); dcR /= Math.max(1, a.frames());
        if (Math.max(Math.abs(dcL), Math.abs(dcR)) > 0.001) {
            for (int i = 0; i < a.frames(); i++) { a.l[i] -= (float) dcL; a.r[i] -= (float) dcR; }
            r.notes.add(String.format(Locale.US, "Preserve: DC offset removed (left %.4f, right %.4f)", dcL, dcR));
        }
        int flat = Distortion.flatPeaks(a);
        if (flat >= 20) r.notes.add("Preserve: " + flat + " flat-topped peaks are already in the source; left as they are");
        double lufs = Loudness.measure(a).integrated, tp = Oversample.truePeakDb(a);
        double gain = askedLufs - lufs, room = r.ceilingDb - GAIN_ONLY_MARGIN_DB - tp;
        if (gain > room) {
            if (gain - room > GAIN_ONLY_SHORT_LU) return null;
            gain = room;
        }
        Audio master = a.gained(gain);
        double check = Oversample.truePeakDb(master);
        if (check > r.ceilingDb - GAIN_ONLY_MARGIN_DB / 2) master = master.gained(r.ceilingDb - GAIN_ONLY_MARGIN_DB - check);
        r.master = master;
        r.stages.add(new Point("Gain only", master));
        r.after = Listen.to(master);
        r.notes.add(String.format(Locale.US, "Preserve: gain only, %+.2f dB. No EQ, restoration, compression, colour, clipping, density or limiting. True peak %.2f dBTP (ceiling %.1f, %.1f dB margin)",
                gain, r.after.truePeakDb, r.ceilingDb, GAIN_ONLY_MARGIN_DB));
        if (askedLufs - r.after.loudness.integrated > 0.15)
            r.notes.add(String.format(Locale.US, "Asked for %.1f LUFS, stopped at %.1f: a little quieter instead of limiting", askedLufs, r.after.loudness.integrated));
        r.verdict = "Gain only: nothing was added that could distort";
        r.streaming = Streaming.check(master);
        r.notes.add("Streaming check: " + r.streaming.verdict());
        r.seconds = (System.nanoTime() - t0) / 1e9;
        return r;
    }

    /** Writes the two delivery files and returns them: source-rate 24-bit, and 44.1 kHz 16-bit. */
    public static java.io.File[] deliver(Result r, java.io.File folder, String name) throws java.io.IOException {
        java.io.File hi = new java.io.File(folder, name + "_24bit.wav");
        java.io.File cd = new java.io.File(folder, name + "_16bit_44k.wav");
        Wav.write(hi, r.master, 24);
        Audio low = Resample.to(r.master, 44100);
        double over = Oversample.truePeakDb(low) - r.ceilingDb;
        if (over > 0) low = low.gained(-over - 0.005);
        Wav.write(cd, low, 16);
        return new java.io.File[]{hi, cd};
    }

    /** The session sheet, in plain words. */
    public static String sheet(Session s, List<Result> results) {
        StringBuilder b = new StringBuilder();
        Listen in = s.before;
        b.append(String.format(Locale.US, "As it came in: %.1f LUFS, %.1f LU range, %.1f dBTP%n", in.loudness.integrated, in.loudness.lra, in.truePeakDb));
        for (String n : s.notes) b.append(n).append('\n');
        for (Result r : results) {
            Listen a = r.after;
            b.append(String.format(Locale.US, "%n%s: %.1f LUFS, %.1f LU range, %.1f dBTP%n", r.take.label, a.loudness.integrated, a.loudness.lra, a.truePeakDb));
            for (String n : r.notes) b.append(n).append('\n');
        }
        return b.toString();
    }

    private static double robustPeak(Audio a) {
        int block = a.rate / 100, n = a.frames() / block, i = 0;
        double[] peaks = new double[Math.max(1, n)];
        for (int b = 0; b < n; b++) {
            double q = 0;
            for (int k = 0; k < block; k++, i++) q = Math.max(q, Math.max(Math.abs(a.l[i]), Math.abs(a.r[i])));
            peaks[b] = q;
        }
        return Listen.db(Control.percentile(peaks, n, 0.995));
    }

    private static Stack stack(int rate, double gainDb, double robustDb, double ceilingDb, Recipe take, float[] calm) {
        double peak = robustDb + gainDb;
        double excess = Math.max(0, peak - ceilingDb);
        double clipShare = Math.min(take.maxClipDb, take.clipPortion * excess);
        return new Stack(rate, gainDb, Math.max(ceilingDb, peak - clipShare), clipShare, ceilingDb, calm);
    }

    private static final class Rendered { Audio audio; Stack.Stats stats; double lufs; }

    /**
     * The automatic check. If added distortion is likely to be heard, the clipper stands
     * back at those moments and the limiter takes over. If that is not enough, the take
     * comes down a little in level, because a clean master matters more than the number.
     */
    private static Rendered cleanUp(Rendered[] held, Audio pre, Audio reference, Loudness.Result preLoud, double startGain, double most, double robust, double ceiling,
                                    double asked, Recipe take, Result r, Progress p) {
        p.at(take.label + ": checking for distortion", 88);
        Rendered best = held[0];
        held[0] = null;
        double gain = startGain;
        Distortion.Report report = Distortion.check(reference, gain, best.audio);
        final int found = report.audible;
        float[] calm = null;
        for (int round = 0; round < 3 && !report.passed(); round++) {
            p.at(take.label + ": easing clipping", 90 + round * 2);
            calm = Distortion.calm(report, calm, pre.seconds());
            double tryGain = round == 0 ? gain : gain - 0.4;
            // Round one always replaces the take. Later rounds might not, so it waits on storage.
            Session saved = null;
            if (round > 0) {
                saved = new Session();
                saved.keep(best.audio);
                best.audio = null;
            } else {
                best = null;
            }
            Rendered now;
            Distortion.Report again;
            try {
                now = render(pre, preLoud, tryGain, robust, ceiling, take, true, calm);
                if (round == 0 && asked - now.lufs > 0.08) {
                    double got = now.lufs;
                    now = null;
                    tryGain = Math.min(most, tryGain + Math.min(0.6, (asked - got) / 0.6));
                    now = render(pre, preLoud, tryGain, robust, ceiling, take, true, calm);
                }
                again = Distortion.check(reference, tryGain, now.audio);
                // Giving up level is only worth it if it actually removes spots.
                if (again.audible >= report.audible && round > 0) {
                    now = null;
                    best.audio = saved.load();
                    break;
                }
            } finally {
                if (saved != null) saved.release();
            }
            best = now;
            gain = tryGain;
            report = again;
        }
        r.distortion = report;
        int fixed = Math.max(0, found - report.audible);
        if (found == 0) r.verdict = report.borderline == 0 ? "Passed" : "Passed, " + report.borderline + " borderline";
        else if (report.passed()) r.verdict = "Fixed " + fixed + " spot" + (fixed == 1 ? "" : "s") + ", passed";
        else r.verdict = report.audible + " spot" + (report.audible == 1 ? "" : "s") + " may be audible";
        r.notes.add("Distortion check: " + r.verdict);
        return best;
    }

    private static Rendered render(Audio pre, Loudness.Result preLoud, double gain, double robust, double ceiling, Recipe take, boolean full) {
        return render(pre, preLoud, gain, robust, ceiling, take, full, null);
    }

    private static Rendered render(Audio pre, Loudness.Result preLoud, double gain, double robust, double ceiling, Recipe take, boolean full, float[] calm) {
        Stack[] holder = new Stack[1];
        Oversample.Factory f = rate -> holder[0] = stack(rate, gain, robust, ceiling, take, calm);
        Audio out = full ? Oversample.run4x(pre, f) : Oversample.run1x(pre, f);
        Rendered r = new Rendered();
        r.audio = out; r.stats = holder[0].stats;
        r.lufs = Loudness.measure(out).integrated;
        return r;
    }

    private static double densityFor(double askedLufs) {
        String test = System.getProperty("density");
        if (test != null) return Double.parseDouble(test);
        return askedLufs < -11.5 ? 0 : askedLufs < -10.5 ? 1.5 : 2.0;
    }

    /** Past this average, limiting flattens the song, so a take stops short of its target. */
    private static final double MOST_LIMITING_DB = 1.5;

    private static final class Level { double gain, most = Double.MAX_VALUE; }

    /** Quick 1x renders to find the gain; the real 4x render then only needs a nudge. */
    private static Level search(Audio pre, Loudness.Result preLoud, double asked, double ceiling, double robust, Recipe take) {
        Level out = new Level();
        double gain = asked - preLoud.integrated, last = 0, lastGot = 0, safe = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 9; i++) {
            Rendered now = render(pre, preLoud, gain, robust, ceiling, take, false);
            if (now.stats.limiterMeanDb() > (take.preserve || take.protectedTake ? Mastered.MOST_LIMITING_DB : MOST_LIMITING_DB)) {
                out.most = Math.min(out.most, gain);
                gain = safe > Double.NEGATIVE_INFINITY ? (safe + out.most) / 2 : gain - 1.5;
                if (out.most - safe < 0.15) { gain = safe; break; }
                continue;
            }
            safe = Math.max(safe, gain);
            double err = asked - now.lufs;
            if (Math.abs(err) < 0.05) break;
            double slope = i == 0 ? 0.6 : Math.max(0.15, Math.min(1.0, (now.lufs - lastGot) / Math.max(1e-3, gain - last)));
            last = gain; lastGot = now.lufs;
            double next = gain + Math.max(-3, Math.min(3, err / slope));
            if (next >= out.most) next = (gain + out.most) / 2;
            if (out.most - gain < 0.15 && err > 0) break;
            gain = next;
        }
        out.gain = safe > Double.NEGATIVE_INFINITY && gain > safe ? safe : gain;
        return out;
    }

    /** A section's EQ moves as plain words for the notes ("Lows (below 90 Hz) +0.8 dB, Air ..."), or "none". */
    private static String moves(Eq.Moves m) {
        java.util.List<String> d = m.describe();
        return d.isEmpty() ? "none" : String.join(", ", d);
    }
}
