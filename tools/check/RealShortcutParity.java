package com.dennis.masterroom.engine;

import com.dennis.masterroom.ui.GenreShortcuts;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Locale;
import static com.dennis.masterroom.engine.Target.Style.*;

/** Independent full-track Clean comparisons for user-provided stereo recordings.
 * No samples are written outside the session's private temporary directory. */
public final class RealShortcutParity {
    private static void require(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    private static GenreBlend manual(GenreShortcuts s) {
        switch (s) {
            case NEW_WAVE: return new GenreBlend(Arrays.asList(EIGHTIES_POP,SYNTH_POP,ALT_ROCK),new double[]{.40,.35,.25});
            case SYNTH_ROCK: return new GenreBlend(Arrays.asList(SYNTH_POP,ALT_ROCK,AMBIENT),new double[]{.60,.25,.15});
            case POST_GRUNGE: return new GenreBlend(Arrays.asList(GRUNGE,ALT_ROCK,SOFT_ROCK),new double[]{.50,.35,.15});
            case ARENA_ROCK: return new GenreBlend(Arrays.asList(POWER_BALLAD,HARD_ROCK,CLASSIC_ROCK),new double[]{.50,.35,.15});
            case NASHVILLE_POP: return new GenreBlend(Arrays.asList(COUNTRY,COUNTRY_ROCK,POP_ROCK),new double[]{.60,.25,.15});
            case AUSTRALIAN_COUNTRY: return new GenreBlend(Arrays.asList(BUSH_COUNTRY,CLASSIC_COUNTRY,FOLK),new double[]{.55,.35,.10});
            default: throw new AssertionError(s);
        }
    }
    private static GenreBlend reloaded(GenreShortcuts shortcut) {
        GenreBlend selected=shortcut.blend();
        return GenreBlend.parse(new GenreBlend(selected.styles(),selected.weights()).store());
    }
    private static double[] moveValues(Eq.Moves m) {
        return new double[]{m.lowDb,m.lowMidDb,m.presenceDb,m.airDb,m.sideAirDb,m.sideLowMidDb,m.sideMidDb,m.monoBelowHz};
    }
    private static Engineer.Result render(Audio audio, GenreBlend blend) {
        Engineer.Options options=new Engineer.Options();
        options.keepSource=true;
        options.restoration=Engineer.Restoration.CONSERVATIVE;
        options.protectMastered=false;
        Engineer.Session session=Engineer.prepare(audio.copy(),blend.target(false),-14,options,(s,p)->{});
        try { return Engineer.master(session,Engineer.Take.CLEAN.recipe(),-14,(s,p)->{}); }
        finally { session.release(); }
    }
    public static void main(String[] args) throws Exception {
        File f=new File(args[0]);
        Engineer.workDir=Files.createTempDirectory("genre-real-check").toFile();
        Audio audio=Wav.read(f);
        String source=AudioIntegrity.hash(audio);
        String file=AudioIntegrity.fileHash(f);
        Listen heard=Listen.to(audio);
        System.out.printf(Locale.US,"SOURCE\t%s\t%d\t%d\t%s\t%s\t%.6f\t%.6f%n",f.getName(),audio.rate,audio.frames(),file,source,heard.loudness.integrated,heard.truePeakDb);
        int targetChecks=0;
        for (GenreShortcuts s:GenreShortcuts.values()) {
            GenreBlend chosen=reloaded(s), reference=manual(s);
            require(chosen.store().equals(reference.store()),"stored genre mismatch");
            for (boolean commercial:new boolean[]{false,true}) {
                Target a=chosen.target(commercial), b=reference.target(commercial);
                require(Arrays.equals(a.midDb,b.midDb)&&Arrays.equals(a.sideRelDb,b.sideRelDb),"curve mismatch");
                Target x=a.forSong(heard),y=b.forSong(heard);
                require(Arrays.equals(x.midDb,y.midDb)&&Arrays.equals(x.sideRelDb,y.sideRelDb),"song-adapted curve mismatch");
                require(Arrays.equals(moveValues(Eq.decide(heard,x,x.strength())),moveValues(Eq.decide(heard,y,y.strength()))),"EQ moves mismatch");
                targetChecks++;
            }
        }
        System.out.println("TARGETS_PASS\t"+targetChecks);
        for(int i=1;i<args.length;i++){
            GenreShortcuts shortcut=GenreShortcuts.valueOf(args[i]);
            long start=System.nanoTime();
            Engineer.Result manual=render(audio,manual(shortcut));
            String hash=AudioIntegrity.hash(manual.master);
            System.out.printf(Locale.US,"MANUAL\t%s\t%s\t%.9f\t%.9f\t%.2f%n",shortcut,hash,manual.after.loudness.integrated,manual.after.truePeakDb,(System.nanoTime()-start)/1e9);
            Engineer.Result actual=render(audio,reloaded(shortcut));
            String other=AudioIntegrity.hash(actual.master);
            require(hash.equals(other)&&Arrays.equals(manual.master.l,actual.master.l)&&Arrays.equals(manual.master.r,actual.master.r),"PCM mismatch");
            require(manual.after.loudness.integrated==actual.after.loudness.integrated&&manual.after.truePeakDb==actual.after.truePeakDb,"metric mismatch");
            require(actual.master.frames()==audio.frames()&&actual.master.rate==audio.rate,"format mismatch");
            require(actual.after.truePeakDb<=actual.ceilingDb+.05,"ceiling violation");
            require(source.equals(AudioIntegrity.hash(audio))&&file.equals(AudioIntegrity.fileHash(f)),"source modified");
            System.out.printf(Locale.US,"PAIR_PASS\t%s\t%s\t%.9f\t%.9f\t%s\t%.2f%n",shortcut,other,actual.after.loudness.integrated,actual.after.truePeakDb,actual.streaming.status(),(System.nanoTime()-start)/1e9);
        }
        if (Engineer.workDir.list().length != 0) System.out.println("Private work directory contains diagnostic scratch; retained in temporary storage.");
        else Engineer.workDir.delete();
        System.out.println("REAL_SHORTCUT_PARITY_PASS");
    }
}
