package com.dennis.masterroom.engine;

import java.io.File;
import java.io.PrintWriter;

/**
 * Writes v0.9 masters (Clean, Preserve, protected Punch on a dense source) as 24-bit WAV and FLAC, reopens
 * them with ExportCheck and writes its numbers to export-check.csv, so tools/verify_export.py can compare
 * them with ffmpeg's independent meter. Usage: V09Export <folder>
 */
public final class V09Export {
    public static void main(String[] args) throws Exception {
        File dir = new File(args.length > 0 ? args[0] : "v09-export"); dir.mkdirs();
        Target t = Target.builtIn(Target.Style.values()[0]);
        Engineer.Progress q = (s, p) -> {};
        Audio song = AudioIntegrity.song(44100, 40, 11);
        Engineer.Options prot = new Engineer.Options(); prot.protectMastered = true;
        try (PrintWriter out = new PrintWriter(new File(dir, "export-check.csv"))) {
            out.println("file,format,bits,rate,frames,lufs,true_peak_db,pcm_differences,integrity,ok");
            Object[][] runs = {{song, new Engineer.Options(), Engineer.Take.CLEAN.recipe(), "dynamic_clean"}, {song, new Engineer.Options(), Engineer.preserve(), "dynamic_preserve"},
                    {V09Checks.denseMaster(song), prot, Engineer.Take.PUNCH.recipe(), "dense_protected_punch"}, {V09Checks.denseMaster(song), prot, Engineer.preserve(), "dense_preserve"}};
            for (Object[] r : runs) {
                Engineer.Session s = Engineer.prepare((Audio) r[0], t, -14, (Engineer.Options) r[1], q);
                Engineer.Result m = Engineer.master(s, (Engineer.Recipe) r[2], -14, q);
                File wav = new File(dir, r[3] + "_24bit.wav"), flac = new File(dir, r[3] + "_24bit.flac");
                Wav.write(wav, m.master, 24);
                Flac.encode(wav, flac, new Release.Info());
                for (File f : new File[]{wav, flac}) {
                    ExportCheck.Result e = ExportCheck.verify(f, m.master, 24, 44100);
                    out.printf(java.util.Locale.US, "%s,%s,%d,%d,%d,%.3f,%.3f,%d,%s,%s%n", e.file, e.format, e.bits, e.rate, e.frames, e.lufs, e.truePeakDb, e.pcmDifferences, e.integrityOk, e.ok());
                }
                s.release();
            }
        }
        System.out.println("written to " + dir);
    }
}
