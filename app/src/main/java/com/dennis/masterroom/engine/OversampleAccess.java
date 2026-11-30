package com.dennis.masterroom.engine;

/** For the phone's own checks: set the oversampler's thread count and master a song to a hash. */
public final class OversampleAccess {
    private OversampleAccess() {}

    public static int threads() { return Oversample.threads; }

    public static void threads(int n) { Oversample.threads = Math.max(2, Math.min(8, n)); }

    /** Prepares and masters one Clean take at -14 LUFS (Rock) and returns a hash of its samples. */
    public static String masterHash(Audio song) throws Exception {
        Engineer.Session s = Engineer.prepare(new Audio[]{song.copy()}, Target.builtIn(Target.Style.ROCK, false), -14, new Engineer.Options(), (x, p) -> {});
        try {
            Audio m = Engineer.master(s, Engineer.Take.CLEAN, -14, (x, p) -> {}).master;
            java.security.MessageDigest d = java.security.MessageDigest.getInstance("SHA-256");
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(8 * m.frames());
            for (int i = 0; i < m.frames(); i++) { b.putFloat(m.l[i]); b.putFloat(m.r[i]); }
            byte[] digest = d.digest(b.array());
            StringBuilder h = new StringBuilder();
            for (int i = 0; i < 8; i++) h.append(String.format("%02x", digest[i]));
            return h.toString();
        } finally {
            s.release();
        }
    }
}
