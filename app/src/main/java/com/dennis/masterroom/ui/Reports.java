package com.dennis.masterroom.ui;

import com.dennis.masterroom.engine.Analysis;
import com.dennis.masterroom.engine.Listen;
import com.dennis.masterroom.engine.SourceInfo;
import com.dennis.masterroom.engine.Spotify;
import com.dennis.masterroom.engine.Streaming;

import java.util.Locale;

/**
 * The phone's extra session-sheet sections: what the source is, a delivery check measured from the
 * saved files, the Spotify estimate, the encoding diagnostic and before/after measurements. Words
 * only; nothing here changes audio. Every figure is measured; estimates are called estimates.
 */
final class Reports {
    private Reports() {}

    static String source(SourceInfo info, Listen before, Analysis.Profile p, boolean stems) {
        StringBuilder b = new StringBuilder("\n\nSOURCE\n");
        if (stems) b.append("Stems, mixed here before mastering\n");
        else if (info != null) {
            b.append(info.words()).append(String.format(Locale.US, ", %.1f kHz", info.rate / 1000.0));
            if (info.usedBits > 0 && !info.lossy) b.append(info.usedBits >= 32 ? ", samples finer than 24-bit" : ", samples use " + info.usedBits + " bits");
            b.append('\n');
            for (String n : info.notes()) b.append(n).append('\n');
        }
        b.append(String.format(Locale.US, "Measured: %.1f LUFS integrated, %.1f LU loudness range, %.1f dBTP true peak, %.1f dBFS sample peak%n",
                before.loudness.integrated, before.loudness.lra, before.truePeakDb, before.peakDb));
        if (p != null) {
            b.append(Analysis.describe(p));
            String h = Analysis.history(p, 48);
            if (!h.isEmpty()) b.append("Short-term loudness across the song: ").append(h).append('\n');
        }
        return b.toString();
    }

    /**
     * @param hi the master as rendered (its 24-bit file holds these samples plus dither below -140 dBFS)
     * @param cd the 16-bit 44.1 kHz file, read back from storage and measured
     */
    static String take(String label, Listen hi, int rate, Listen cd, double asked, double ceiling,
                       Streaming.Report streaming, Analysis.Profile source, Analysis.Profile master) {
        StringBuilder b = new StringBuilder(String.format(Locale.US, "%n%s%n", label.toUpperCase(Locale.US)));
        b.append(String.format(Locale.US, "Delivery check, measured: 24-bit WAV at %.1f kHz (the source's own rate, not resampled): %.1f LUFS, %.1f dBTP",
                rate / 1000.0, hi.loudness.integrated, hi.truePeakDb));
        if (cd != null) b.append(String.format(Locale.US, ". 16-bit 44.1 kHz WAV, read back from the file: %.1f LUFS, %.1f dBTP", cd.loudness.integrated, cd.truePeakDb));
        b.append('\n');
        double off = hi.loudness.integrated - asked;
        b.append(String.format(Locale.US, "Asked for %.1f LUFS with a %.1f dBTP ceiling: ", asked, ceiling));
        if (Math.abs(off) <= 0.5) b.append("loudness met");
        else if (off < 0) b.append(String.format(Locale.US, "%.1f LU quieter than asked. It stopped short rather than squash the song to reach the number", -off));
        else b.append(String.format(Locale.US, "%.1f LU louder than asked", off));
        boolean peaksOk = hi.truePeakDb <= ceiling + 0.05 && (cd == null || cd.truePeakDb <= ceiling + 0.05);
        b.append(peaksOk ? ", true peak within the ceiling" : String.format(Locale.US, ", true peak %.1f dB over the ceiling", Math.max(hi.truePeakDb, cd == null ? -99 : cd.truePeakDb) - ceiling));
        b.append('\n');
        b.append("Spotify, estimated:\n").append(Spotify.summary(hi.loudness.integrated, hi.truePeakDb, hi.peakDb)).append('\n');
        b.append(Streaming.describe(streaming, hi.truePeakDb)).append('\n');
        if (source != null && master != null) {
            b.append(Analysis.compare(source, master));
            String h = Analysis.history(master, 48);
            if (!h.isEmpty()) b.append("Short-term loudness across the song: ").append(h).append('\n');
        }
        return b.toString();
    }

    static String spotifyNote() { return Spotify.NOTE; }
}
