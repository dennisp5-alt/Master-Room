package com.dennis.masterroom.engine;

import java.io.File;
import java.util.Locale;
import java.util.Random;

/**
 * Attribution runs for the quality audit (measurement only). The Clean take is rendered with one shared stage
 * switched off at a time, so each stage's share of the measured change can be read off:
 *   default | clean-up off (resonance + top-end) | restoration OFF (also harshness and sibilance) | protection forced.
 * Also: the 15 kHz tone sidebands by configuration, and the click repair on plucked/percussive synthetic material.
 *   java -Xmx6g -cp build/host com.dennis.masterroom.engine.QualityAblation REAL_DIR
 */
public final class QualityAblation {
    public static void main(String[] a) throws Exception {
        Locale.setDefault(Locale.US);
        File dir = new File(a.length > 0 ? a[0] : "/home/claude/real");
        System.out.println("QUALITY ABLATION (Clean take, ask -14 LUFS; balance change level-matched, as in QualityAudit)");
        Object[][] songs = {
                {"synthetic", AudioIntegrity.song(48000, 30, 11), Target.Style.ROCK},
                {"country(Fishin)", Wav.read(new File(dir, "Karissa_Hobbs___Lets_Go_Fishin.wav")), Target.Style.COUNTRY},
                {"orchestra(Hungarian)", Wav.read(new File(dir, "Hungarian_Dance_number_5___All.wav")), Target.Style.CLASSICAL},
                {"electronic(VibeAce)", Wav.read(new File(dir, "Kevin_MacLeod___Vibe_Ace.wav")), Target.Style.ELECTRONIC},
        };
        for (Object[] s : songs) {
            Audio src = (Audio) s[1];
            int[] on = QualityAudit.onsets(src);
            System.out.println(" " + s[0]);
            for (int cfg = 0; cfg < 5; cfg++) {
                Engineer.Options o = new Engineer.Options();
                String nm;
                switch (cfg) {
                    case 0: nm = "default"; break;
                    case 1: nm = "cleanUpOff"; o.cleanUp = false; break;
                    case 2: nm = "restOFF"; o.restoration = Engineer.Restoration.OFF; break;
                    case 3: nm = "conservative"; o.restoration = Engineer.Restoration.CONSERVATIVE; break;
                    default: nm = "protected"; o.forceProtect = true;
                }
                Engineer.Session ses = Engineer.prepare(new Audio[]{src.copy()}, Target.builtIn((Target.Style) s[2], false), -14, o, QualityAudit.QUIET);
                QualityAudit.Out out = new QualityAudit.Out(); out.take = nm;
                out.r = Engineer.master(ses, Engineer.Take.CLEAN, -14, QualityAudit.QUIET);
                System.out.print(QualityAudit.row(nm, src, out, on));
                for (String n : ses.notes) if (n.startsWith("Resonance") || n.startsWith("Harshness") || n.startsWith("Applied")) System.out.println("            note: " + n);
                ses.release();
            }
        }

        System.out.println("\n 15 kHz tone (non-harmonic components below 20 kHz) by configuration, Clean take");
        for (int cfg = 0; cfg < 3; cfg++) {
            Engineer.Options o = new Engineer.Options();
            if (cfg == 1) o.cleanUp = false;
            if (cfg == 2) o.restoration = Engineer.Restoration.OFF;
            Audio t = QualityAudit.tone("alias15k", 48000, 12);
            Engineer.Session ses = Engineer.prepare(new Audio[]{t.copy()}, Target.builtIn(Target.Style.ROCK, false), -14, o, QualityAudit.QUIET);
            Engineer.Result r = Engineer.master(ses, Engineer.Take.CLEAN, -14, QualityAudit.QUIET);
            System.out.printf("  %-12s %s  | comp %.2f dB avg%n", new String[]{"default", "cleanUpOff", "restOFF"}[cfg], QualityAudit.distortion("alias15k", r.master), r.compressMeanDb);
            for (String n : ses.notes) if (n.startsWith("Resonance") || n.startsWith("Harshness") || n.startsWith("EQ")) System.out.println("            note: " + n);
            ses.release();
        }

        System.out.println("\n Click repair on clean plucked and percussive synthetic material (any repair is a false positive)");
        for (int k = 0; k < 4; k++) {
            Audio p = plucks(44100, 30, k);
            Repair.Outcome out = Repair.apply(p.copy(), true);
            System.out.printf("  %-28s clicks %d dropouts %d burst %s%n", new String[]{"nylon plucks 1 ms attack", "steel plucks 0.2 ms attack", "rimshots/sticks", "castanets 0.1 ms"}[k], out.clicks, out.dropouts, out.startBurst);
        }
        System.out.println("QUALITY ABLATION DONE");
    }

    /** Clean plucked or struck notes with very fast attacks (no clicks in the signal). */
    static Audio plucks(int rate, int secs, int kind) {
        Audio a = new Audio(rate * secs, rate);
        Random r = new Random(9 + kind);
        double attack = kind == 0 ? 0.001 : kind == 1 ? 0.0002 : kind == 2 ? 0.0003 : 0.0001;
        for (double t0 = 0.3; t0 < secs - 1; t0 += 0.18 + 0.25 * r.nextDouble()) {
            double f = 110 * Math.pow(2, r.nextInt(30) / 12.0), amp = 0.15 + 0.25 * r.nextDouble(), pan = r.nextDouble();
            int s = (int) (t0 * rate);
            for (int i = 0; i < rate * 0.8 && s + i < a.frames(); i++) {
                double t = i / (double) rate, env = Math.min(1, t / attack) * Math.exp(-t * (kind >= 2 ? 40 : 5));
                double x = kind >= 2 ? r.nextGaussian() * 0.5 + Math.sin(2 * Math.PI * (kind == 2 ? 900 : 2400) * t)
                        : Math.sin(2 * Math.PI * f * t) + 0.4 * Math.sin(4 * Math.PI * f * t) + 0.2 * Math.sin(6 * Math.PI * f * t);
                a.l[s + i] += (float) (amp * env * x * (1 - pan) * 0.6);
                a.r[s + i] += (float) (amp * env * x * pan * 0.6);
            }
        }
        return a;
    }
}
