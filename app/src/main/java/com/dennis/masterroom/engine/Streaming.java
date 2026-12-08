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
        public boolean safe() { return worstPeakDb <= 0; }
        public String verdict() {
            if (lines.isEmpty()) return "Could not be run on this phone";
            StringBuilder b = new StringBuilder();
            for (Line l : lines) b.append(b.length() == 0 ? "" : ", ").append(String.format(Locale.US, "%s %.1f dBTP", l.name, l.truePeakDb));
            return (safe() ? "Safe after encoding: " : "May clip after encoding: ") + b;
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
    public static Report checkFull(Audio master) { return run(master, true); }

    private static Report run(Audio master, boolean full) {
        Report out = new Report();
        if (full) out.coverage = "full track " + Distortion.clock(master.seconds());
        try {
            Audio piece = Resample.to(full ? master : loudest(master), 44100);
            double lufs = Loudness.measure(piece).integrated;
            File wav = File.createTempFile("mr-streaming-", ".wav", Engineer.workDir()), mp3 = File.createTempFile("mr-streaming-", ".mp3", Engineer.workDir());
            try {
                Wav.write(wav, piece, 16);
                for (int kbps : new int[]{320, 128}) {
                    Engineer.checkStop();
                    out.attempted++;
                    try {
                        Release.encode(wav, mp3, new Release.Info(), kbps);
                        Audio back = Release.decode(mp3);
                        if (full && Math.abs(back.frames() - piece.frames()) > 44100 / 2)
                            out.failures.add(String.format(Locale.US, "MP3 %d: decoded %.1f s of %.1f s", kbps, back.seconds(), piece.seconds()));
                        add(out, "MP3 " + kbps, back, lufs);
                    } catch (IOException | RuntimeException | OutOfMemoryError e) {
                        if (e instanceof Engineer.Stopped) throw (Engineer.Stopped) e;
                        out.failures.add("MP3 " + kbps + ": " + why(e));
                    }
                }
            } finally {
                wav.delete();
                mp3.delete();
            }
            Codec phone = phoneCodec;
            if (phone != null) {
                Engineer.checkStop();
                out.attempted++;
                try {
                    add(out, phone.name(), phone.roundTrip(piece), lufs);
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    if (e instanceof Engineer.Stopped) throw (Engineer.Stopped) e;
                    out.failures.add(phone.name() + ": " + why(e));
                }
            }
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            if (e instanceof Engineer.Stopped) throw (Engineer.Stopped) e;
            out.failures.add("could not prepare the audio: " + why(e));
        }
        return out;
    }

    private static String why(Throwable e) { return e instanceof OutOfMemoryError ? "not enough memory" : String.valueOf(e.getMessage()); }

    private static void add(Report out, String name, Audio decoded, double lufs) {
        double peak = Oversample.truePeakDb(decoded);
        out.lines.add(new Line(name, peak, Loudness.measure(decoded).integrated - lufs));
        out.worstPeakDb = Math.max(out.worstPeakDb, peak);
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
