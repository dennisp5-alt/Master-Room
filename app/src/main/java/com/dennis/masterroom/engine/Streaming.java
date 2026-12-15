package com.dennis.masterroom.engine;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Streaming services and download stores do not play your WAV: they play a lossy copy,
 * and encoding can push peaks higher. This encodes the song's loudest 12 seconds the way
 * they would, decodes it again and measures what actually comes back.
 */
public final class Streaming {
    /** Round-trips audio through a codec the phone provides, such as AAC. */
    public interface Codec {
        String name();
        Audio roundTrip(Audio in) throws IOException;
    }

    public static final class Line {
        public final String name; public final double truePeakDb, lufsChange;
        Line(String name, double truePeakDb, double lufsChange) { this.name = name; this.truePeakDb = truePeakDb; this.lufsChange = lufsChange; }
    }

    public static final class Report {
        public final List<Line> lines = new ArrayList<>();
        public double worstPeakDb = Double.NEGATIVE_INFINITY;
        /** v0.9: what was covered ("loudest 12 s" or "full track m:ss"), how many codecs were tried, and every failure in words. */
        public String coverage = "loudest 12 s";
        public int attempted;
        public final List<String> failures = new ArrayList<>();
        /** COMPLETE: every codec tried came back. INCOMPLETE: some did not. FAILED: none did. Never treated as a pass when not COMPLETE. */
        public String status() { return attempted == 0 ? "NOT RUN" : failures.isEmpty() && lines.size() == attempted ? "COMPLETE" : lines.isEmpty() ? "FAILED" : "INCOMPLETE"; }
        /** Why a check did not run at all (e.g. not enough memory), when status() is NOT RUN. */
        public String notRunReason = "";
        /** v0.9.1: safe only when every codec tried came back (COMPLETE) and none decoded over 0 dBTP. */
        public boolean safe() { return "COMPLETE".equals(status()) && worstPeakDb <= 0; }
        /** Codecs this device does not have (not tried, so neither failed nor passed). */
        public final List<String> unavailable = new ArrayList<>();
        public String verdict() {
            String missing = unavailable.isEmpty() ? "" : "; not tested (unavailable): " + String.join(", ", unavailable);
            if (lines.isEmpty()) return (failures.isEmpty() ? "Could not be run on this phone" : "Failed: " + String.join("; ", failures)) + missing;
            StringBuilder b = new StringBuilder();
            for (Line l : lines) b.append(b.length() == 0 ? "" : ", ").append(String.format(Locale.US, "%s %.1f dBTP", l.name, l.truePeakDb));
            String head = safe() ? "Safe after encoding: " : !"COMPLETE".equals(status()) ? "Incomplete, not verified (" + String.join("; ", failures) + "). Measured: " : "May clip after encoding: ";
            return head + b + missing;
        }
    }

    /**
     * The phone's wording: the master's own true peak, then the peaks measured after each local
     * encode and decode, as a diagnostic. No lossy result is required to stay under the master's
     * ceiling, because encoders overshoot between samples. These are this phone's and LAME's
     * encoders, not Spotify's own processing.
     */
    public static String describe(Report r, double masterTruePeakDb) {
        StringBuilder b = new StringBuilder(String.format(Locale.US, "Master true peak %.1f dBTP.", masterTruePeakDb));
        if (r == null || r.lines.isEmpty()) return b.append(" The encoding check could not be run on this phone.").toString();
        b.append(" After encoding (diagnostic):");
        for (int i = 0; i < r.lines.size(); i++) {
            Line l = r.lines.get(i);
            b.append(i == 0 ? " " : ", ").append(String.format(Locale.US, "%s %.1f dBTP", l.name, l.truePeakDb));
        }
        b.append(". Lossy encoding often adds a few tenths of a dB between samples");
        b.append(r.worstPeakDb > 0 ? "; over 0 dBTP it may distort in a player that does not leave headroom." : "; nothing went over 0 dBTP.");
        b.append(" Local encoders, not Spotify's own processing.");
        return b.toString();
    }

    /** Set by the app. Tests run without it. */
    public static volatile Codec phoneCodec;

    private static final int EXCERPT_SECONDS = 12;

    private Streaming() {}

    public static Report check(Audio master) { return run(master, false); }

    /**
     * v0.9: the same encode, decode and measure over the whole selected master, not 12 seconds. Run for the
     * final master only. A codec that fails or runs out of memory is reported as such, never as safe.
     */
    public static Report checkFull(Audio master) {
        long need = (long) master.frames() * 8L * 4L; // float stereo, about four copies alive at once (resampled, WAV, decoded, measuring)
        if (need > freeMemory()) {
            Report r = new Report();
            r.coverage = "full track " + Distortion.clock(master.seconds());
            r.notRunReason = String.format(java.util.Locale.US, "not enough memory for a %s track (needs about %d MB, %d MB free); the 12-second check still ran",
                    Distortion.clock(master.seconds()), need >> 20, freeMemory() >> 20);
            return r;
        }
        return run(master, true);
    }

    /** Memory the check may use; replaceable in tests. */
    static java.util.function.LongSupplier memory = () -> { Runtime rt = Runtime.getRuntime(); return rt.maxMemory() - (rt.totalMemory() - rt.freeMemory()); };
    static long freeMemory() { return memory.getAsLong(); }
    /** Codec delay and padding allowed in a decoded duration (AAC primes 1024-2112 samples and pads a frame). */
    static final double DURATION_SLACK_SECONDS = 0.25;

    private static Report run(Audio master, boolean full) {
        Report out = new Report();
        if (full) out.coverage = "full track " + Distortion.clock(master.seconds());
        try {
            Audio piece = Resample.to(full ? master : loudest(master), 44100);
            double lufs = Loudness.measure(piece).integrated;
            final int[] rates = {320, 128};
            final File wav = File.createTempFile("mr-streaming-", ".wav", Engineer.workDir());
            final File[] mp3 = new File[rates.length];
            // v0.9.5: the MP3 encodes stream from the 16-bit file with little memory, so both run at once, beside
            // the phone's AAC round trip. Decoding and measuring still happen one at a time, as before.
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(rates.length, job -> {
                Thread t = new Thread(job, "mp3-check");
                t.setDaemon(true);
                return t;
            });
            try {
                for (int i = 0; i < rates.length; i++) mp3[i] = File.createTempFile("mr-streaming-", ".mp3", Engineer.workDir());
                Wav.write(wav, piece, 16);
                List<java.util.concurrent.Future<?>> encodes = new ArrayList<>();
                for (int i = 0; i < rates.length; i++) {
                    final File to = mp3[i];
                    final int kbps = rates[i];
                    encodes.add(pool.submit(() -> { Release.encode(wav, to, new Release.Info(), kbps); return null; }));
                }
                Codec phone = phoneCodec;
                Line aac = null;
                String aacFailure = null;
                if (phone != null) {
                    Engineer.checkStop();
                    try {
                        Audio back = phone.roundTrip(piece);
                        if (Math.abs(back.seconds() - piece.seconds()) > DURATION_SLACK_SECONDS)
                            aacFailure = String.format(Locale.US, "%s: decoded %.2f s of %.2f s (incomplete output)", phone.name(), back.seconds(), piece.seconds());
                        else aac = measure(phone.name(), back, lufs);
                    } catch (IOException | RuntimeException | OutOfMemoryError e) {
                        if (e instanceof Engineer.Stopped) throw (Engineer.Stopped) e;
                        aacFailure = phone.name() + ": " + why(e);
                    }
                }
                for (int i = 0; i < rates.length; i++) {
                    Engineer.checkStop();
                    out.attempted++;
                    int kbps = rates[i];
                    try {
                        finish(encodes.get(i));
                        Audio back = Release.decode(mp3[i]);
                        if (Math.abs(back.seconds() - piece.seconds()) > DURATION_SLACK_SECONDS)
                            out.failures.add(String.format(Locale.US, "MP3 %d: decoded %.2f s of %.2f s (incomplete output)", kbps, back.seconds(), piece.seconds()));
                        else add(out, measure("MP3 " + kbps, back, lufs));
                    } catch (IOException | RuntimeException | OutOfMemoryError e) {
                        if (e instanceof Engineer.Stopped) throw (Engineer.Stopped) e;
                        out.failures.add("MP3 " + kbps + ": " + why(e));
                    }
                }
                if (phone == null) out.unavailable.add("AAC (no encoder on this device)");
                else {
                    out.attempted++;
                    if (aac != null) add(out, aac); else out.failures.add(aacFailure);
                }
            } finally {
                pool.shutdownNow();
                wav.delete();
                for (File f : mp3) if (f != null) f.delete();
            }
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            if (e instanceof Engineer.Stopped) throw (Engineer.Stopped) e;
            out.failures.add("could not prepare the audio: " + why(e));
        }
        return out;
    }

    /** Waits for an encode, passing on what stopped it. */
    private static void finish(java.util.concurrent.Future<?> f) throws IOException {
        try {
            f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof IOException) throw (IOException) c;
            if (c instanceof RuntimeException) throw (RuntimeException) c;
            if (c instanceof OutOfMemoryError) throw (OutOfMemoryError) c;
            throw new IOException(String.valueOf(c), c);
        }
    }

    private static String why(Throwable e) { return e instanceof OutOfMemoryError ? "not enough memory" : String.valueOf(e.getMessage()); }

    private static Line measure(String name, Audio decoded, double lufs) {
        return new Line(name, Oversample.truePeakDb(decoded), Loudness.measure(decoded).integrated - lufs);
    }

    private static void add(Report out, Line line) {
        out.lines.add(line);
        out.worstPeakDb = Math.max(out.worstPeakDb, line.truePeakDb);
    }

    private static Audio loudest(Audio a) {
        int want = Math.min(a.frames(), EXCERPT_SECONDS * a.rate);
        int step = a.rate;
        double[] energy = new double[a.frames() / step + 2];
        for (int i = 0; i < a.frames(); i++) energy[i / step] += a.l[i] * a.l[i] + a.r[i] * a.r[i];
        int span = want / step, best = 0;
        double sum = 0, top = -1;
        for (int b = 0; b < energy.length; b++) {
            sum += energy[b];
            if (b >= span) sum -= energy[b - span];
            if (b >= span - 1 && sum > top) { top = sum; best = b - span + 1; }
        }
        int start = Math.min(a.frames() - want, Math.max(0, best) * step);
        Audio out = new Audio(want, a.rate);
        System.arraycopy(a.l, start, out.l, 0, want);
        System.arraycopy(a.r, start, out.r, 0, want);
        return out;
    }
}
