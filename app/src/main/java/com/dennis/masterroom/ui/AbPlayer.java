package com.dennis.masterroom.ui;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

import com.dennis.masterroom.engine.Preview;
import com.dennis.masterroom.engine.Spectrum;
import com.dennis.masterroom.engine.Wav;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/**
 * Level-matched comparison. Every version plays from the same place and switching is
 * instant, with a short crossfade. Louder versions are turned down to the quietest one,
 * because the louder of two versions nearly always sounds better for that reason alone.
 *
 * Lifecycle: one playback thread and one audio output at a time, created on play. The thread owns
 * its output: only the thread releases it, as it exits, so an output is never released while a
 * write could still be using it, even when a write is stuck and the wait for the thread runs out.
 * Ending playback (clear, release, close) signals the thread, unblocks its write and waits for it
 * outside this object's lock; files are closed under each file's own lock, which the thread
 * holds while reading, so a late thread finds them closed and stops. The player can be used
 * again afterwards, with a fresh thread and output.
 */
final class AbPlayer {
    static final class Version {
        final String name; final File file; final double lufs, peakDb; final boolean master;
        final Wav.Header header; final RandomAccessFile raf; float gain = 1;
        /** @param master a take from the newest round: these play at their real level */
        Version(String name, File file, double lufs, double peakDb, boolean master) throws IOException {
            this.name = name; this.file = file; this.lufs = lufs; this.peakDb = peakDb; this.master = master;
            header = Wav.header(file);
            raf = new RandomAccessFile(file, "r");
        }
    }

    private static final int CHUNK = 2048;
    /** Largest frame the WAV reader accepts: stereo 64-bit float. */
    private static final int MOST_FRAME_BYTES = 2 * 8;

    /**
     * Where the audio goes. The phone's AudioTrack, or a stand-in for the checks. Only the playback
     * thread writes and releases; play, pause, halt and head may come from other threads at any time
     * and must do nothing once the output is released.
     */
    interface Output {
        int sampleRate();
        void play();
        /** Pause, drop what is queued and stop: this also releases a write that is waiting. */
        void halt();
        void pause();
        /** Blocking write of interleaved stereo floats; negative on error. */
        int write(float[] data, int frames2);
        long head();
        /** Called once, by the playback thread only. */
        void release();
    }

    interface Outputs { Output open(int rate); }

    /** Replaced by the checks; the app uses the phone's AudioTrack. */
    static volatile Outputs outputs = TrackOutput::open;

    /** AudioTrack behind the Output calls. Control calls never touch a released track. */
    static final class TrackOutput implements Output {
        private final AudioTrack t;
        private boolean released;
        private TrackOutput(AudioTrack t) { this.t = t; }

        static Output open(int rate) {
            AudioFormat format = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build();
            int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT);
            try {
                AudioTrack made = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                        .setAudioFormat(format).setBufferSizeInBytes(Math.max(min, CHUNK * 8 * 2)).build();
                if (made.getState() != AudioTrack.STATE_INITIALIZED) { made.release(); return null; }
                return new TrackOutput(made);
            } catch (RuntimeException e) {
                return null;
            }
        }

        @Override public int sampleRate() { return t.getSampleRate(); }
        @Override public synchronized void play() { if (!released) try { t.play(); } catch (IllegalStateException ignored) { } }
        @Override public synchronized void pause() { if (!released) try { t.pause(); } catch (IllegalStateException ignored) { } }
        @Override public synchronized void halt() { if (!released) try { t.pause(); t.flush(); t.stop(); } catch (IllegalStateException ignored) { } }
        @Override public int write(float[] data, int n) { return t.write(data, 0, n, AudioTrack.WRITE_BLOCKING); }
        @Override public synchronized long head() { return released ? 0 : t.getPlaybackHeadPosition() & 0xFFFFFFFFL; }
        @Override public synchronized void release() { if (!released) { released = true; t.release(); } }
    }
    private final List<Version> versions = new ArrayList<>();
    private volatile int active;
    private volatile boolean playing;
    private boolean matched = true;
    private volatile Preview preview;
    private volatile long position;
    /** Guards thread and track: who owns the audio output right now. */
    private final Object audioLock = new Object();
    private Thread thread;
    private volatile Output track;
    /** Guards only the swap of track, so the thread never waits on audioLock (held while joining it). */
    private final Object trackLock = new Object();
    /** The thread runs only while this matches the generation it was started with. */
    private volatile int generation;
    private static final long JOIN_MS = 2000;

    // Bars for what is being heard. Audio waits in the track's buffer before it reaches the
    // speaker, so each set is kept with its place in the stream and shown when that plays.
    private static final int KEPT = 64;
    private final Object barsLock = new Object();
    private final float[][] kept = new float[KEPT][Spectrum.BARS];
    private final long[] keptAt = new long[KEPT];
    private long sent;
    private int keptCount;

    /** Fills out for the moment being heard now. Returns false when nothing is playing. */
    boolean barsNow(float[] out) {
        Output t = track;
        if (!playing || t == null) return false;
        long head = t.head();
        synchronized (barsLock) {
            for (int back = 1; back <= Math.min(keptCount, KEPT); back++) {
                int i = (keptCount - back) % KEPT;
                if (keptAt[i] <= head) {
                    System.arraycopy(kept[i], 0, out, 0, out.length);
                    return true;
                }
            }
        }
        return false;
    }

    synchronized void add(Version v) throws IOException {
        if (!versions.isEmpty() && versions.get(0).header.rate != v.header.rate) {
            v.raf.close();
            throw new IOException("Needs the same sample rate as the song (" + versions.get(0).header.rate + " Hz)");
        }
        versions.add(v);
        applyMatch();
    }

    /** Playback gain only: the files on disk are never touched. */
    private void applyMatch() {
        double reference = Double.MAX_VALUE, quietest = Double.MAX_VALUE;
        for (Version x : versions) {
            quietest = Math.min(quietest, x.lufs);
            if (x.master) reference = Math.min(reference, x.lufs);
        }
        // Everything meets the masters at their own level, so they sound as they will once
        // saved. Anything brought up stops short of clipping playback.
        if (reference == Double.MAX_VALUE) reference = quietest;
        for (Version x : versions) {
            double db = Math.min(reference - x.lufs, Math.max(0, -0.1 - x.peakDb));
            x.gain = matched ? (float) Math.pow(10, db / 20) : 1f;
        }
    }

    synchronized void setMatched(boolean on) {
        matched = on;
        applyMatch();
    }

    synchronized boolean isMatched() { return matched; }

    /** A listening preview on playback only. worn is the buds playing it, if we know them. */
    synchronized void setPreview(Preview.Mode mode, Preview.Mode worn) {
        preview = mode == Preview.Mode.FULL || versions.isEmpty() ? null : new Preview(mode, versions.get(0).header.rate, worn);
    }

    /** The playback trim on one version, in dB. */
    synchronized double trimDb(int i) {
        return 20 * Math.log10(Math.max(1e-6, versions.get(i).gain));
    }

    /** Ends playback and lets go of every version and its file. */
    void clear() {
        stopAudio();
        synchronized (this) {
            for (Version v : versions) close(v);
            versions.clear();
            active = 0; position = 0;
        }
    }

    private static void close(Version v) {
        synchronized (v.raf) { try { v.raf.close(); } catch (IOException ignored) { } }
    }

    synchronized int size() { return versions.size(); }
    synchronized Version get(int i) { return versions.get(i); }
    void select(int i) { active = i; }
    boolean isPlaying() { return playing; }

    synchronized double fraction() {
        if (versions.isEmpty()) return 0;
        return (double) position / Math.max(1, versions.get(0).header.frames);
    }

    synchronized void seek(double fraction) {
        if (!versions.isEmpty()) position = (long) (Math.max(0, Math.min(1, fraction)) * versions.get(0).header.frames);
    }

    void play() {
        synchronized (audioLock) {
            if (playing || size() == 0) return;
            int rate;
            synchronized (this) {
                if (versions.isEmpty()) return;
                rate = versions.get(0).header.rate;
            }
            Output t = track;
            boolean alive = thread != null && thread.isAlive();
            // An output made for another sample rate (a different song) is not reused.
            if (alive && t != null && t.sampleRate() == rate) {
                playing = true;
                t.play();
                return;
            }
            stopAudioLocked();
            Output made = outputs.open(rate);
            if (made == null) return;
            synchronized (trackLock) { track = made; }
            synchronized (barsLock) { sent = 0; keptCount = 0; }
            playing = true;
            made.play();
            final int gen = ++generation;
            thread = new Thread(() -> loop(gen, made), "ab-player");
            thread.start();
        }
    }

    void pause() {
        playing = false;
        Output t = track;
        if (t != null) t.pause();
    }

    /**
     * Stops the thread and releases the audio output, but keeps the versions, so a screen closing
     * frees the speaker while the session stays ready to play again.
     */
    void releaseAudio() { stopAudio(); }

    /** Everything goes: thread, output and files. The player can still be filled and used again. */
    void close() { clear(); }

    private void stopAudio() {
        synchronized (audioLock) { stopAudioLocked(); }
    }

    private void stopAudioLocked() {
        playing = false;
        generation++;
        Thread t = thread;
        Output tr;
        synchronized (trackLock) { tr = track; track = null; }
        thread = null;
        // Halting unblocks a write the thread may be waiting in; the thread then releases the output.
        if (tr != null) tr.halt();
        if (t != null && t != Thread.currentThread()) {
            t.interrupt();
            try { t.join(JOIN_MS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            // Still alive: its write is stuck. It keeps its output and releases it when the write
            // returns; nothing here touches that output again.
            if (t.isAlive()) lateThreads++;
        } else if (tr != null) {
            tr.release();
        }
    }

    /** Threads that outlived the wait (stuck in a write), for the checks. */
    volatile int lateThreads;

    /** Whether a playback thread is running now, for the checks. */
    boolean threadAlive() {
        synchronized (audioLock) { return thread != null && thread.isAlive(); }
    }

    private boolean read(Version v, long at, byte[] raw, float[] l, float[] r) throws IOException {
        synchronized (v.raf) {
            if (!v.raf.getChannel().isOpen()) throw new IOException("closed");
            int step = v.header.frameBytes();
            long left = v.header.frames - at;
            if (left <= 0) { java.util.Arrays.fill(l, 0); java.util.Arrays.fill(r, 0); return false; }
            int frames = (int) Math.min(CHUNK, left);
            v.raf.seek(v.header.dataStart + at * step);
            v.raf.readFully(raw, 0, frames * step);
            Wav.decode(v.header, raw, frames, l, r);
            for (int i = 0; i < frames; i++) { l[i] *= v.gain; r[i] *= v.gain; }
            for (int i = frames; i < CHUNK; i++) { l[i] = 0; r[i] = 0; }
            return true;
        }
    }

    private void loop(int gen, Output out) {
        try {
            run(gen, out);
        } finally {
            // The only place an output is released: after this thread's last write. If the thread is
            // ending by itself (its files closed under it), the player stops pointing at the output too.
            synchronized (trackLock) { if (track == out) track = null; }
            out.release();
        }
    }

    private void run(int gen, Output out) {
        byte[] raw = new byte[CHUNK * MOST_FRAME_BYTES];
        float[] al = new float[CHUNK], ar = new float[CHUNK], bl = new float[CHUNK], br = new float[CHUNK];
        float[] mix = new float[CHUNK * 2];
        int heard = active;
        Spectrum analysis;
        synchronized (this) {
            if (versions.isEmpty()) return;
            analysis = new Spectrum(versions.get(0).header.rate);
        }
        float[] bars = new float[Spectrum.BARS];
        try {
            while (generation == gen) {
                if (!playing) { Thread.sleep(25); continue; }
                Version now, was;
                int want = active;
                synchronized (this) {
                    if (versions.isEmpty() || want >= versions.size()) { playing = false; continue; }
                    now = versions.get(want);
                    was = versions.get(Math.min(heard, versions.size() - 1));
                }
                long at = position;
                boolean more = read(now, at, raw, al, ar);
                if (was != now) {
                    read(was, at, raw, bl, br);
                    for (int i = 0; i < CHUNK; i++) {
                        float k = (float) i / CHUNK;
                        mix[2 * i] = al[i] * k + bl[i] * (1 - k);
                        mix[2 * i + 1] = ar[i] * k + br[i] * (1 - k);
                    }
                } else {
                    for (int i = 0; i < CHUNK; i++) { mix[2 * i] = al[i]; mix[2 * i + 1] = ar[i]; }
                }
                heard = want;
                Preview p = preview;
                if (p != null) p.process(mix, CHUNK);
                analysis.bars(mix, bars);
                synchronized (barsLock) {
                    int i = keptCount % KEPT;
                    System.arraycopy(bars, 0, kept[i], 0, bars.length);
                    keptAt[i] = sent;
                    keptCount++;
                }
                if (generation != gen) break;
                int wrote = out.write(mix, CHUNK * 2);
                if (wrote < 0) break;
                synchronized (barsLock) { sent += CHUNK; }
                if (position == at) position = at + CHUNK;
                if (!more) { position = 0; playing = false; out.pause(); }
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            if (generation == gen) playing = false;
        }
    }
}
