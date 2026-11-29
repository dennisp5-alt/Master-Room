package com.dennis.masterroom.engine;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

/**
 * Working-copy checks: each session has its own file, no session deletes another's, stopping and
 * failing leave nothing behind once released, and stale clean-up only takes Master Room's own
 * orphans.  java -cp build/host com.dennis.masterroom.engine.WorkFileChecks
 */
public final class WorkFileChecks {
    private static int failed;

    public static void main(String[] a) throws Exception {
        File dir = Files.createTempDirectory("workfiles").toFile();
        Engineer.workDir = dir;
        Engineer.Progress quiet = (s, p) -> {};
        Audio song = AudioIntegrity.song(44100, 8, 4);

        // Two sessions at once (the desktop renders while another waits): neither loses its copy.
        Engineer.Session one = Engineer.prepare(new Audio[]{song.copy()}, Target.builtIn(Target.Style.ROCK), -14, new Engineer.Options(), quiet);
        File first = one.preparedFile();
        Engineer.Session two = Engineer.prepare(new Audio[]{song.copy()}, Target.builtIn(Target.Style.ROCK), -14, new Engineer.Options(), quiet);
        check("each session has its own working copy", first != null && two.preparedFile() != null && !first.equals(two.preparedFile()));
        check("a new session does not delete a live one's copy", first.exists());
        check("both copies are in the app's working folder", first.getParentFile().equals(dir) && two.preparedFile().getParentFile().equals(dir));
        Engineer.Result r = Engineer.master(one, Engineer.Take.CLEAN, -14, quiet);
        check("the first session still masters after the second was prepared", r.master != null && r.master.frames() == song.frames());
        one.release();
        one.release();
        check("release removes the copy, and twice is harmless", !first.exists());
        two.release();
        check("nothing held after both release", Engineer.liveCopies() == 0 && list(dir) == 0);

        // Stopping in the middle of a take: the take's own spare copy is gone, only the session's remains.
        Engineer.Session s = Engineer.prepare(new Audio[]{song.copy()}, Target.builtIn(Target.Style.ROCK), -10, new Engineer.Options(), quiet);
        Engineer.Progress stopLate = (step, p) -> { if (p >= 90) Engineer.requestStop(true); };
        boolean stopped = false;
        try {
            Engineer.master(s, Engineer.Take.PUNCH, -10, stopLate);
        } catch (Engineer.Stopped e) {
            stopped = true;
        } finally {
            Engineer.requestStop(false);
        }
        check("stop request ends the take", stopped);
        check("after stopping, only the session's copy is held", Engineer.liveCopies() == 1 && list(dir) == 1);
        s.release();
        check("after release, nothing is left", Engineer.liveCopies() == 0 && list(dir) == 0);

        // Stale clean-up: only Master Room's own orphans, and only when not in use.
        File orphan = touch(dir, "mr-prepared-12345.raw"), oldStyle = touch(dir, "prepared98765.raw"), other = touch(dir, "someone-else.raw");
        Engineer.Session live = Engineer.prepare(new Audio[]{song.copy()}, Target.builtIn(Target.Style.ROCK), -14, new Engineer.Options(), quiet);
        int removedYoung = Engineer.cleanStale(3600_000L);
        check("young orphans are left alone (another process may own them)", removedYoung == 0 && orphan.exists());
        int removed = Engineer.cleanStale(0);
        check("stale clean-up takes the two orphans", removed == 2 && !orphan.exists() && !oldStyle.exists());
        check("stale clean-up leaves other apps' files", other.exists());
        check("stale clean-up leaves a live session's copy", live.preparedFile().exists());
        live.release();
        other.delete();

        // A failure inside prepare (too short) holds nothing.
        try {
            Engineer.prepare(new Audio[]{new Audio(44100, 44100)}, Target.builtIn(Target.Style.ROCK), -14, new Engineer.Options(), quiet);
        } catch (IllegalArgumentException expected) { }
        check("a refused song leaves nothing behind", Engineer.liveCopies() == 0 && list(dir) == 0);

        dir.delete();
        System.out.println(failed == 0 ? "WORK FILE CHECKS PASSED" : "WORK FILE CHECKS FAILED: " + failed);
        if (failed > 0) System.exit(1);
    }

    private static int list(File dir) { String[] n = dir.list(); return n == null ? 0 : n.length; }

    private static File touch(File dir, String name) throws Exception {
        File f = new File(dir, name);
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(1); }
        f.setLastModified(System.currentTimeMillis() - 1000);
        return f;
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok) failed++;
    }
}
