package com.dennis.masterroom.engine;

import java.util.Locale;

/**
 * The oversampler on more threads gives the same bits: true peak and a full master, at 2 threads
 * (how it ran before) and at 4 and 8, must match exactly. Also times them.
 *   java -cp build/host com.dennis.masterroom.engine.SpeedChecks
 */
public final class SpeedChecks {
    private static int failed;

    public static void main(String[] a) throws Exception {
        int keep = Oversample.threads;
        Audio song = AudioIntegrity.song(48000, 40, 8);
        Engineer.Progress quiet = (s, p) -> {};
        String[] hashes = new String[3];
        double[] peaks = new double[3];
        int[] counts = {2, 4, 8};
        for (int i = 0; i < 3; i++) {
            Oversample.threads = counts[i];
            long t0 = System.nanoTime();
            peaks[i] = Oversample.truePeakDb(song);
            double tpMs = (System.nanoTime() - t0) / 1e6;
            t0 = System.nanoTime();
            Engineer.Session s = Engineer.prepare(new Audio[]{song.copy()}, Target.builtIn(Target.Style.ROCK, false), -10, new Engineer.Options(), quiet);
            Engineer.Result r = Engineer.master(s, Engineer.Take.PUNCH, -10, quiet);
            double ms = (System.nanoTime() - t0) / 1e6;
            hashes[i] = AudioIntegrity.hash(r.master);
            s.release();
            System.out.printf(Locale.US, "  %d threads: true peak %.6f dBTP in %.0f ms, master %s in %.0f ms%n", counts[i], peaks[i], tpMs, hashes[i], ms);
        }
        // Odd lengths and tiny files: stretches and blocks that do not divide evenly.
        boolean odd = true;
        for (int frames : new int[]{1, 100, 4096, 4097, 48000 * 3 + 17}) {
            Audio x = new Audio(java.util.Arrays.copyOf(song.l, frames), java.util.Arrays.copyOf(song.r, frames), 48000);
            Oversample.threads = 2;
            double two = Oversample.truePeakDb(x);
            Oversample.threads = 8;
            odd &= Oversample.truePeakDb(x) == two;
        }
        // A stop inside a helper thread still arrives as a stop.
        boolean stopped = false;
        Oversample.threads = 8;
        Engineer.requestStop(true);
        try { Oversample.truePeakDb(song); } catch (Engineer.Stopped e) { stopped = true; } finally { Engineer.requestStop(false); }
        Oversample.threads = keep;
        check("true peak identical at 2, 4 and 8 threads", peaks[0] == peaks[1] && peaks[1] == peaks[2]);
        check("full master bit-identical at 2, 4 and 8 threads", hashes[0].equals(hashes[1]) && hashes[1].equals(hashes[2]));
        check("odd lengths and tiny files: same true peak in stretches", odd);
        check("Stop pressed during a parallel job arrives as Stop", stopped);
        System.out.println(failed == 0 ? "SPEED CHECKS PASSED" : "SPEED CHECKS FAILED: " + failed);
        if (failed > 0) System.exit(1);
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok) failed++;
    }
}
