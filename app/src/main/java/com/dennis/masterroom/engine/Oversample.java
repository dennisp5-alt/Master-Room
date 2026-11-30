package com.dennis.masterroom.engine;

/**
 * 4x up and down sampling around the stages that create new harmonics.
 *
 * Speed: this is most of a render's work (about 60% of it, measured). It runs across the phone's
 * cores: each channel's four upsampling phases are separate jobs, each block's downsampled output
 * is split into ranges, and a true-peak measurement is split into stretches of the song, each
 * started from the real samples before it. Every output value is still computed by the same loop,
 * in the same order of additions, so the audio is bit-identical however many threads run.
 */
final class Oversample {
    static final int FACTOR = 4, TAPS = 257;
    /** Round-trip delay in source frames. */
    static final int LATENCY = (TAPS - 1) / FACTOR;
    private static final double[] H = design();

    private static double[] design() {
        double[] h = new double[TAPS];
        double c = (TAPS - 1) / 2.0, beta = 10.06, sum = 0;
        for (int i = 0; i < TAPS; i++) {
            double t = i - c;
            double sinc = t == 0 ? 0.25 : Math.sin(Math.PI * t / 4) / (Math.PI * t);
            double r = t / c;
            h[i] = sinc * bessel(beta * Math.sqrt(Math.max(0, 1 - r * r))) / bessel(beta);
            sum += h[i];
        }
        for (int i = 0; i < TAPS; i++) h[i] /= sum;
        return h;
    }

    private static double bessel(double x) {
        double s = 1, t = 1;
        for (int k = 1; k < 40; k++) { t *= (x / (2 * k)) * (x / (2 * k)); s += t; if (t < 1e-14 * s) break; }
        return s;
    }

    /** Streaming upsampler for one channel. */
    static final class Up {
        private final int hist = (TAPS - 1) / FACTOR + 1;
        private final double[] x;
        Up(int block) { x = new double[hist + block]; }
        void run(float[] in, int off, int n, double[] out) {
            load(in, off, n);
            for (int p = 0; p < FACTOR; p++) phase(p, n, out);
            shift(n);
        }

        void load(float[] in, int off, int n) {
            for (int i = 0; i < n; i++) x[hist + i] = off + i >= 0 && off + i < in.length ? in[off + i] : 0;
        }

        /** Every FACTOR-th output, from phase p: the same sum as before for each output value. */
        void phase(int p, int n, double[] out) {
            double[] h = H;
            for (int i = 0; i < n; i++) {
                int now = hist + i;
                double s = 0;
                for (int k = 0, j = p; j < TAPS; k++, j += FACTOR) s += h[j] * x[now - k];
                out[i * FACTOR + p] = s * FACTOR;
            }
        }

        void shift(int n) { System.arraycopy(x, n, x, 0, hist); }
    }

    /** Streaming downsampler for one channel. */
    static final class Down {
        private final double[] z;
        Down(int block) { z = new double[TAPS + block * FACTOR]; }
        void run(double[] in, int n, double[] out) {
            load(in, n);
            range(0, n, out);
            shift(n);
        }

        void load(double[] in, int n) { System.arraycopy(in, 0, z, TAPS, n * FACTOR); }

        /** Outputs from..to-1, each the same sum as before. */
        void range(int from, int to, double[] out) {
            double[] h = H;
            for (int i = from; i < to; i++) {
                int now = TAPS + i * FACTOR;
                double s = 0;
                for (int j = 0; j < TAPS; j++) s += h[j] * z[now - j];
                out[i] = s;
            }
        }

        void shift(int n) { System.arraycopy(z, n * FACTOR, z, 0, TAPS); }
    }

    /** One stage of signal path. Runs at [rate] and may delay audio by latency() samples. */
    interface Stage {
        void process(double[] l, double[] r, int n);
        int latency();
    }

    interface Factory { Stage make(int internalRate); }

    private static final int BLOCK = 4096;

    /** Runs a stage at 4x. Output has the same length and timing as the input. */
    static Audio run4x(Audio in, Factory factory) {
        Stage stage = factory.make(in.rate * FACTOR);
        int stageDelay = stage.latency();
        if (stageDelay % FACTOR != 0) throw new IllegalStateException("stage latency must divide by 4");
        int delay = LATENCY + stageDelay / FACTOR;
        int frames = in.frames();
        Audio out = new Audio(frames, in.rate);
        Up ul = new Up(BLOCK), ur = new Up(BLOCK);
        Down dl = new Down(BLOCK), dr = new Down(BLOCK);
        double[] hl = new double[BLOCK * FACTOR], hr = new double[BLOCK * FACTOR], ol = new double[BLOCK], or = new double[BLOCK];
        long total = (long) frames + delay;
        long written = 0;
        for (long pos = 0; pos < total; pos += BLOCK) {
            Engineer.checkStop();
            final int n = (int) Math.min(BLOCK, total - pos), at = (int) Math.min(pos, frames);
            up(ul, ur, in, at, n, hl, hr);
            stage.process(hl, hr, n * FACTOR);
            down(dl, dr, hl, hr, n, ol, or);
            for (int i = 0; i < n; i++, written++) {
                long idx = written - delay;
                if (idx >= 0 && idx < frames) { out.l[(int) idx] = (float) ol[i]; out.r[(int) idx] = (float) or[i]; }
            }
        }
        return out;
    }

    /**
     * Threads the filters may use: the device's cores, at most 8. 2 is how it ran before
     * (left and right side by side); the checks compare the two.
     */
    static volatile int threads = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
    private static java.util.concurrent.ThreadPoolExecutor pool;

    private static synchronized java.util.concurrent.ExecutorService pool() {
        if (pool == null) {
            pool = new java.util.concurrent.ThreadPoolExecutor(7, 7, 30, java.util.concurrent.TimeUnit.SECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<>(), r -> { Thread t = new Thread(r, "fir"); t.setDaemon(true); return t; });
            pool.allowCoreThreadTimeOut(true);
        }
        return pool;
    }

    /** Runs the jobs, the first in this thread and the rest on the pool, and waits for all. */
    private static void parallel(Runnable... jobs) {
        java.util.concurrent.Future<?>[] f = new java.util.concurrent.Future<?>[jobs.length];
        for (int i = 1; i < jobs.length; i++) f[i] = pool().submit(jobs[i]);
        RuntimeException failed = null;
        try { jobs[0].run(); } catch (RuntimeException e) { failed = e; }
        for (int i = 1; i < jobs.length; i++) {
            try {
                f[i].get();
            } catch (java.util.concurrent.ExecutionException e) {
                // Pass Stop (and any other error) through as itself, so a stopped render stays "stopped".
                Throwable c = e.getCause();
                if (failed == null) failed = c instanceof RuntimeException ? (RuntimeException) c : new RuntimeException(c);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (failed == null) failed = new RuntimeException(e);
            }
        }
        if (failed != null) throw failed;
    }

    /** Both channels up: split into as many jobs as there are threads (up to 2 channels x 4 phases). */
    private static void up(Up ul, Up ur, Audio in, int at, int n, double[] hl, double[] hr) {
        ul.load(in.l, at, n);
        ur.load(in.r, at, n);
        int per = Math.max(1, Math.min(FACTOR, threads / 2));
        Runnable[] jobs = new Runnable[2 * per];
        for (int c = 0; c < 2; c++) {
            final Up u = c == 0 ? ul : ur;
            final double[] out = c == 0 ? hl : hr;
            for (int g = 0; g < per; g++) {
                final int first = g, step = per;
                jobs[c * per + g] = () -> { for (int p = first; p < FACTOR; p += step) u.phase(p, n, out); };
            }
        }
        parallel(jobs);
        ul.shift(n);
        ur.shift(n);
    }

    /** Both channels down: each block's output split into ranges. */
    private static void down(Down dl, Down dr, double[] hl, double[] hr, int n, double[] ol, double[] or) {
        dl.load(hl, n);
        dr.load(hr, n);
        int per = Math.max(1, threads / 2);
        Runnable[] jobs = new Runnable[2 * per];
        for (int c = 0; c < 2; c++) {
            final Down d = c == 0 ? dl : dr;
            final double[] out = c == 0 ? ol : or;
            for (int g = 0; g < per; g++) {
                final int from = n * g / per, to = n * (g + 1) / per;
                jobs[c * per + g] = () -> d.range(from, to, out);
            }
        }
        parallel(jobs);
        dl.shift(n);
        dr.shift(n);
    }

    /** Same stage at the source rate: used for a quick search before the real render. */
    static Audio run1x(Audio in, Factory factory) {
        Stage stage = factory.make(in.rate);
        int delay = stage.latency(), frames = in.frames();
        Audio out = new Audio(frames, in.rate);
        double[] l = new double[BLOCK], r = new double[BLOCK];
        long total = (long) frames + delay, written = 0;
        for (long pos = 0; pos < total; pos += BLOCK) {
            Engineer.checkStop();
            int n = (int) Math.min(BLOCK, total - pos);
            for (int i = 0; i < n; i++) {
                long p = pos + i;
                l[i] = p < frames ? in.l[(int) p] : 0;
                r[i] = p < frames ? in.r[(int) p] : 0;
            }
            stage.process(l, r, n);
            for (int i = 0; i < n; i++, written++) {
                long idx = written - delay;
                if (idx >= 0 && idx < frames) { out.l[(int) idx] = (float) l[i]; out.r[(int) idx] = (float) r[i]; }
            }
        }
        return out;
    }

    /**
     * ITU-style true peak in dBTP from the 4x signal. The song is measured in stretches side by
     * side, each stretch's filter started from the real samples before it, so every 4x value is
     * the one a single pass makes; the highest of them is the same whichever stretch finds it.
     */
    static double truePeakDb(Audio a) {
        int frames = a.frames(), total = frames + LATENCY;
        int blocks = (total + BLOCK - 1) / BLOCK;
        int parts = Math.max(1, Math.min(threads, blocks));
        double[] peaks = new double[parts];
        Runnable[] jobs = new Runnable[parts];
        for (int g = 0; g < parts; g++) {
            final int part = g, firstBlock = blocks * g / parts, endBlock = blocks * (g + 1) / parts;
            jobs[g] = () -> peaks[part] = peakOf(a, firstBlock * BLOCK, Math.min(total, endBlock * BLOCK), frames);
        }
        parallel(jobs);
        double peak = 0;
        for (double p : peaks) if (p > peak) peak = p;
        return 20 * Math.log10(Math.max(1e-12, peak));
    }

    /** The highest 4x value from start (a block boundary) to end, with the filter primed on what comes before. */
    private static double peakOf(Audio a, int start, int end, int frames) {
        Up ul = new Up(BLOCK), ur = new Up(BLOCK);
        if (start > 0) {
            // The filter only remembers its last hist inputs: load exactly those, as a single pass would have them.
            int from = start - ul.hist;
            ul.load(a.l, from, ul.hist); ul.shift(ul.hist);
            ur.load(a.r, from, ur.hist); ur.shift(ur.hist);
        }
        double[] hl = new double[BLOCK * FACTOR], hr = new double[BLOCK * FACTOR];
        double peak = 0;
        for (int pos = start; pos < end; pos += BLOCK) {
            Engineer.checkStop();
            final int n = Math.min(BLOCK, end - pos), at = Math.min(pos, frames);
            ul.run(a.l, at, n, hl);
            ur.run(a.r, at, n, hr);
            for (int i = 0; i < n * FACTOR; i++) {
                double x = Math.abs(hl[i]), y = Math.abs(hr[i]);
                if (x > peak) peak = x;
                if (y > peak) peak = y;
            }
        }
        return peak;
    }
}
