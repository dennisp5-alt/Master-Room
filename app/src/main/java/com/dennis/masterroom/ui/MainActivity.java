package com.dennis.masterroom.ui;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.dennis.masterroom.R;
import com.dennis.masterroom.engine.Analysis;
import com.dennis.masterroom.engine.Audio;
import com.dennis.masterroom.engine.Flac;
import com.dennis.masterroom.engine.GenreBlend;
import com.dennis.masterroom.engine.SourceInfo;
import com.dennis.masterroom.engine.Spotify;
import com.dennis.masterroom.engine.Distortion;
import com.dennis.masterroom.engine.Engineer;
import com.dennis.masterroom.engine.Forensics;
import com.dennis.masterroom.engine.Mastered;
import com.dennis.masterroom.engine.Listen;
import com.dennis.masterroom.engine.Preview;
import com.dennis.masterroom.engine.Release;
import com.dennis.masterroom.engine.Spectrum;
import com.dennis.masterroom.engine.Stems;
import com.dennis.masterroom.engine.Streaming;
import com.dennis.masterroom.engine.Target;
import com.dennis.masterroom.engine.Taste;
import com.dennis.masterroom.engine.Wav;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Session screen: load, choose, master. Compare screen: listen, decide, save. */
public final class MainActivity extends Activity {
    private static final int PICK_SONG = 1, PICK_REFERENCE = 2, PICK_MASTER = 3, PICK_STEMS = 4;
    private static final int BARS = 120, BLIND_OFF = 0, BLIND_ON = 1, BLIND_RESULTS = 2;
    private static final double[] LEVELS = {-14, -12, -11, -10};
    private static final String[] STAGES = {"EQ", "DYN", "COMP", "TONE", "CLIP", "LIMIT"};

    /** One version in the comparison. Numbers are always measured, never estimated. */
    private static final class Item {
        String name;
        final String take; final double lufs, lra, truePeak, punch; final double[] mid, side; final float[] bars;
        File[] files;
        boolean saved, earlier;
        Distortion.Report report;
        String verdict = "", streaming = "", notes = "";
        /** v0.9, this run only (not saved with the session): for the release report. NaN when restored. */
        double asked = Double.NaN, ceiling = -1;
        Streaming.Report quick;
        String protection = "";
        /** Highest sample (dBFS), which Spotify's Loud limiter works on; NaN for takes restored from older sessions. */
        double peak = Double.NaN;
        Item(String name, Listen l, float[] bars, File[] files) {
            this(name, name, l.loudness.integrated, l.loudness.lra, l.truePeakDb, l.punchDb, l.midDb, l.sideDb, bars, files);
            peak = l.peakDb;
        }
        Item(String name, String take, double lufs, double lra, double truePeak, double punch, double[] mid, double[] side, float[] bars, File[] files) {
            this.name = name; this.take = take; this.lufs = lufs; this.lra = lra; this.truePeak = truePeak; this.punch = punch;
            this.mid = mid; this.side = side; this.bars = bars; this.files = files;
        }
        double width() { return Listen.fromBands(mid, side).widthDb(); }
        double lowEnd() { return Listen.fromBands(mid, side).lowEndDb(); }
    }

    // The session lives here rather than in the screen, so a render, a selection and
    // playback carry on if Android closes the screen while you are in another app.
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final AbPlayer player = new AbPlayer();
    private static MainActivity current;
    private static Context app;

    private Parts parts;

    private ScrollView sessionScreen, compareScreen;
    private LinearLayout column, styleRow, genreList, levelRow, versionList;
    private TextView songName, songMeta, songAction, measuredLufs, measuredPeak, measuredRange, ceilingLine;
    private TextView referenceLine, statusLine, sheetText, selectedName, timeNow, matchLine, matchState, blindLine, blindState, compareBadge;
    private Button compareLink, masterButton, takeButton, importButton, waveTab, toneTab, matchButton, blindButton;
    private ImageButton playButton;
    private ImageView sheetChevron;
    private ProgressBar progress;
    private MeterView meter;
    private WaveView wave;
    private NeonView neon;
    private Button songPlay;
    private ToneView tone;
    private final View[] leds = new View[STAGES.length], modules = new View[STAGES.length];
    private static final int[] STAGE_COLOURS = {0xFFFFB83D, 0xFF2EE6D6, 0xFF27E36B, 0xFFFF5FA2, 0xFFFF5A36, 0xFF9B6BFF};
    private boolean flashOn = true;
    private int flashTick;

    private TextView albumLine, tasteLine, previewNote;
    private int routeTick;
    private String lastRoute = "";
    private Button albumButton, manageButton;
    private LinearLayout dock, shelfList, previewRow, releasePanel, checkPanel, spotRows;
    private TextView checkLine, streamLine, gapLine, spotifyLine, outputLine;
    private LinearLayout spotifyPanel;
    private LinearLayout strengthRow, gapPanel;
    private Button backToTakes;
    private ImageView releaseChevron;
    private EditText titleField, artistField, albumField, yearField, trackField, isrcField;
    /**
     * The title as typed, kept across screen rebuilds; null means "use the song's name". The title
     * box used to be filled once, when the screen was built, before the last session was restored,
     * so after Android closed the app it held the placeholder "song" and saves were named "song_...".
     */
    private static String titleNow;

    private static final boolean[] stageDone = new boolean[STAGES.length];
    private static Target.Style style = Target.Style.COUNTRY;
    /**
     * Two or three genres blended into one tonal target; null when one genre is chosen. The first
     * genre is the primary and is always also style, which keeps everything that is not the tonal
     * target (stem balance, Yours learning, the reference shelf) on one genre, as before.
     */
    private static GenreBlend blend;
    private static double level = -14;
    private static Uri songUri;
    private static String song = "song", metaNow = "", statusNow = "", sheet = "";
    private static Listen measuredNow;
    private static final List<Item> items = new ArrayList<>();
    private static final List<Integer> order = new ArrayList<>();
    private static int selected, blind = BLIND_OFF, pickedShown = -1, runningStage = -1, progressNow;
    private static boolean matchBeforeBlind = true, saving, working, rendering, stopping, importing, openCompareNext;
    private static double[] targetMid;
    private static File sessionDir;
    /** What the song file really is (codec, bits, rate), once it has been opened. */
    private static SourceInfo sourceNow;
    /** Lossless delivery preference: FLAC, WAV, or both (session report always). */
    private static ExportFormat exportFormat = ExportFormat.FLAC;
    /** Something about the restored session worth saying once, over whichever screen opens. */
    private static String restoreNote;
    private static boolean commercial, cleanUpOn = true;
    /** v0.9 options, both off by default: an extra minimal-intervention take, and a lighter hand on already-mastered sources. */
    private static boolean preserveOn, protectOn;
    /** v0.9.1: manual protection override, full-track codec check, restoration strength. */
    private static boolean forceProtectOn, fullCodecOn = true;
    /** v0.9.1 take selection: which default takes to render (all on by default, as before). */
    private static final java.util.Set<String> takesOff = new java.util.HashSet<>();
    private static Engineer.Restoration restorationNow = Engineer.Restoration.LEGACY;
    /** The settings behind the newest takes, and the song they came from. */
    private static String roundLabel = "", masteredSong;
    private static double refPunch = Double.NaN, refWidth = Double.NaN, refLow = Double.NaN;
    private static Preview.Mode previewMode = Preview.Mode.FULL;
    private static volatile int measureToken;
    private static android.media.MediaPlayer songPlayer;
    private static float[] songLevels;
    private static int songRate = 48000;
    private static int sourceFlatPeaks;
    /** Four stems stand in for a song when these are set. */
    private static Stems.Set stemSet;
    private static final double[] stemDb = new double[Stems.COUNT];
    private static final boolean[] stemMute = new boolean[Stems.COUNT], stemSolo = new boolean[Stems.COUNT];
    private static StemPlayer stemPlayer;
    private static double stemFrom;
    private static boolean stemBusy, stemSeeking, stemManual;
    /** The app sets the balance itself unless asked not to. */
    private static Stems.Reading stemReading;
    private static Stems.Balance stemAuto;
    private static float[] stemRide;
    private LinearLayout stemRows, stemTransport;
    private TextView stemHint, stemTime;
    private Button stemLoad, stemAdjust;
    private SeekBar stemSeek;

    /** Runs on the screen that is showing now, if there is one. */
    private static void ui(Consumer<MainActivity> job) {
        main.post(() -> { if (current != null) job.accept(current); });
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            style = Target.Style.valueOf(getSharedPreferences("choices", MODE_PRIVATE).getString("style", style.name()));
        } catch (IllegalArgumentException ignored) { }
        GenreBlend saved = GenreBlend.parse(getSharedPreferences("choices", MODE_PRIVATE).getString("blend", ""));
        blend = saved != null && saved.isBlend() ? saved : null;
        if (blend != null) style = blend.primary();
        commercial = getSharedPreferences("choices", MODE_PRIVATE).getBoolean("commercial", false);
        cleanUpOn = getSharedPreferences("choices", MODE_PRIVATE).getBoolean("cleanUp", true);
        preserveOn = getSharedPreferences("choices", MODE_PRIVATE).getBoolean("preserveTake", false);
        protectOn = getSharedPreferences("choices", MODE_PRIVATE).getBoolean("protectMastered", false);
        forceProtectOn = getSharedPreferences("choices", MODE_PRIVATE).getBoolean("forceProtect", false);
        fullCodecOn = getSharedPreferences("choices", MODE_PRIVATE).getBoolean("fullCodec", true);
        takesOff.clear();
        takesOff.addAll(getSharedPreferences("choices", MODE_PRIVATE).getStringSet("takesOff", java.util.Collections.emptySet()));
        try { restorationNow = Engineer.Restoration.valueOf(getSharedPreferences("choices", MODE_PRIVATE).getString("restoration", "LEGACY")); }
        catch (IllegalArgumentException e) { restorationNow = Engineer.Restoration.LEGACY; }
        SharedPreferences choices = getSharedPreferences("choices", MODE_PRIVATE);
        exportFormat = ExportFormat.restore(choices.getString("exportFormat", null),
                choices.getBoolean("flac", false));
        if (Streaming.phoneCodec == null) Streaming.phoneCodec = new AacCodec();
        app = getApplicationContext();
        current = this;
        // Working copies live in the app's own cache, each with its own name. At a fresh start no
        // session can be using one, so any left by a killed process are cleared, on the worker so
        // a render queued after it can never lose its file.
        Engineer.workDir = new File(getCacheDir(), "work");
        if (!working) worker.execute(() -> Engineer.cleanStale(0));
        Wav.maxFrames = Limits.maxFrames(this);
        Look.load(this);
        parts = new Parts(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Look.BG);
        GlassBackdrop backdrop = new GlassBackdrop(this);
        backdrop.setSource(this::lightsNow);
        root.addView(backdrop, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        sessionScreen = buildSession();
        compareScreen = buildCompare();
        compareScreen.setVisibility(View.GONE);
        root.addView(sessionScreen);
        root.addView(compareScreen);
        // Status, progress and the main action share one solid dock, so nothing shows through.
        dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setPadding(Look.dp(15), Look.dp(6), Look.dp(15), Look.dp(12));
        dock.setBackgroundColor(0xF20B0E13);
        dock.addView(statusLine, Parts.line(Parts.WRAP, 0));
        dock.addView(progress, Parts.line(Parts.WRAP, 4));
        // Always one tap back to finished takes, wherever you have ended up.
        backToTakes = parts.button("BACK TO YOUR MASTERS", v -> showCompare(true));
        Look.surface(backToTakes, Look.shape(Look.BG, Look.AMBER, 7));
        Look.type(backToTakes, Look.title, 18, Look.AMBER);
        backToTakes.setLetterSpacing(0.1f);
        backToTakes.setVisibility(View.GONE);
        dock.addView(backToTakes, Parts.line(Look.dp(50), 6));
        dock.addView(masterButton, Parts.line(Look.dp(58), 6));
        root.addView(dock, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        setContentView(root);
        refreshReferences();
        refreshAlbum();
        refreshCeiling();
        drawStrength();
        if (items.isEmpty() && !working) loadRound();
        if (stemSet == null && !working) restoreStems();
        drawStems();
        restore();
        if (stemSet != null && measuredNow == null && !working) measureStems();
        main.postDelayed(this::tick, 100);
    }

    /** Puts the screen back to wherever the session has got to. */
    private boolean fillingTitle;

    /** A real song name, not the placeholder used before anything is loaded. */
    private static boolean realSong() { return song != null && !song.isEmpty() && !song.equals("song"); }

    /** Puts the typed title, or else the song's name, in the title box. */
    private void fillTitle() {
        String want = titleNow != null ? titleNow : realSong() ? song : "";
        if (want.equals(titleField.getText().toString())) return;
        fillingTitle = true;
        titleField.setText(want);
        fillingTitle = false;
    }

    private void restore() {
        fillTitle();
        if (hasSource()) {
            songName.setText(song);
            songMeta.setText(metaNow);
            songAction.setText("Change");
        }
        if (measuredNow != null) showMeasured(measuredNow);
        meter.setTarget(level);
        applyBusy();
        progress.setProgress(progressNow);
        statusLine.setText(statusNow);
        lightPath(runningStage);
        sheetText.setText(sheet);
        if (!items.isEmpty() && !order.isEmpty() && !rendering) {
            wave.setFraction(player.fraction());
            compareLink.setVisibility(View.VISIBLE);
        }
        drawPreview();
        refreshCompare();
        if (openCompareNext && !order.isEmpty()) { openCompareNext = false; showCompare(true); }
        // The compare screen hides the status line, so a restore problem is also said out loud.
        if (restoreNote != null) { Toast.makeText(this, restoreNote, Toast.LENGTH_LONG).show(); restoreNote = null; }
    }

    /**
     * How long a render spent with Master Room off screen (switched away, or the screen off). Android
     * gives an app there fewer and slower cores, so the sheet says how much of the time was spent that way.
     * Written on the main thread, read by the render when it finishes.
     */
    private static volatile long awayFrom = 0, awayTotal = 0;

    @Override protected void onPause() {
        super.onPause();
        if (awayFrom == 0) awayFrom = System.nanoTime();
    }

    @Override protected void onResume() {
        super.onResume();
        long from = awayFrom;
        if (from != 0) { awayTotal += System.nanoTime() - from; awayFrom = 0; }
    }

    static String finishedLine(long nanos) {
        long from = awayFrom;
        double away = (awayTotal + (from != 0 ? System.nanoTime() - from : 0)) / 60e9;
        String line = String.format(Locale.US, "%nFinished in %.1f minutes", nanos / 60e9);
        if (away >= 0.1) line += String.format(Locale.US, ", %.1f of them with Master Room off screen (Android runs it more slowly there)", Math.min(away, nanos / 60e9));
        return line;
    }

    @Override protected void onDestroy() {
        if (current == this) current = null;
        // Closed for good, with nothing running: free the speaker and the playback thread. The
        // versions stay, so coming back in the same process still has the comparison ready.
        if (isFinishing() && !working) { player.releaseAudio(); stopSong(); }
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (compareScreen.getVisibility() == View.VISIBLE) showCompare(false);
        else super.onBackPressed();
    }

    /** Moving between screens leaves playback, the selected take and any render running. */
    private void showCompare(boolean on) {
        if (on) stopSong();
        compareScreen.setVisibility(on ? View.VISIBLE : View.GONE);
        sessionScreen.setVisibility(on ? View.GONE : View.VISIBLE);
        dock.setVisibility(on ? View.GONE : View.VISIBLE);
    }

    private ScrollView screen() {
        ScrollView s = new ScrollView(this);
        s.setBackgroundColor(0);
        s.setFillViewport(true);
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(Look.dp(15), Look.dp(16), Look.dp(15), Look.dp(36));
        s.addView(column);
        return s;
    }

    // Session screen ----------------------------------------------------------

    private ScrollView buildSession() {
        ScrollView s = screen();
        // Reserve scroll space for the fixed dock, including on small phones.
        s.setPadding(0, 0, 0, Look.dp(116));
        s.setClipToPadding(false);
        LinearLayout header = parts.row();
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_mark);
        mark.setContentDescription("Master Room");
        header.addView(mark, new LinearLayout.LayoutParams(Look.dp(38), Look.dp(38)));
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        brand.setPadding(Look.dp(10), 0, 0, 0);
        TextView name = parts.text("MASTER ROOM", Look.title, 24, Look.TEXT);
        name.setLetterSpacing(0.15f);
        brand.addView(name);
        TextView tagline = parts.text("AUDIO MASTERING STUDIO", Look.label, 10, Look.AMBER);
        tagline.setLetterSpacing(0.18f);
        brand.addView(tagline);
        header.addView(brand);
        header.addView(parts.grow());
        compareLink = parts.link("COMPARE", v -> showCompare(true));
        compareLink.setVisibility(View.GONE);
        header.addView(compareLink, new LinearLayout.LayoutParams(Parts.WRAP, Look.dp(48)));
        column.addView(header, Parts.line(Look.dp(56), 0));

        // The source strip is deliberately compact: project, file, and action on one line.
        LinearLayout songCard = parts.row();
        songCard.setPadding(Look.dp(10), Look.dp(7), Look.dp(12), Look.dp(7));
        songCard.setMinimumHeight(Look.dp(68));
        Look.surface(songCard, Look.metal(10));
        songCard.setClickable(true);
        songCard.setOnClickListener(v -> pick(PICK_SONG));
        TextView artwork = parts.text("♫", Look.strong, 25, Look.AMBER);
        artwork.setGravity(Gravity.CENTER);
        artwork.setBackground(Look.shape(Look.WELL, Look.AMBER_DIM, 8));
        artwork.setContentDescription("Track artwork placeholder");
        LinearLayout.LayoutParams cover = new LinearLayout.LayoutParams(Look.dp(49), Look.dp(49));
        cover.rightMargin = Look.dp(11);
        songCard.addView(artwork, cover);
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView sourceLabel = parts.text("CURRENT SESSION", Look.label, 10, Look.AMBER);
        sourceLabel.setLetterSpacing(0.09f);
        info.addView(sourceLabel);
        songName = parts.text("No song loaded", Look.strong, 17, Look.TEXT);
        songName.setSingleLine(true);
        songName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(songName);
        songMeta = parts.text("Choose an audio file", Look.body, 11, Look.DIM);
        songMeta.setSingleLine(true);
        songMeta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(songMeta);
        songCard.addView(info, new LinearLayout.LayoutParams(0, Parts.WRAP, 1));
        songAction = parts.text("Load", Look.label, 16, Look.AMBER);
        songAction.setGravity(Gravity.CENTER);
        songAction.setMinWidth(Look.dp(48));
        songCard.addView(songAction, new LinearLayout.LayoutParams(Look.dp(58), Look.dp(48)));
        column.addView(songCard, Parts.line(Parts.WRAP, 7));
        buildStems();

        // One calibrated monitor with real numerical results, not three oversized cards.
        LinearLayout monitor = parts.panel(8, column);
        LinearLayout monitorTitle = parts.row();
        monitorTitle.addView(parts.label("MASTERING MONITOR"));
        monitorTitle.addView(parts.grow());
        TextView sourceMode = parts.text("SOURCE  /  I", Look.mono, 10, Look.AMBER);
        monitorTitle.addView(sourceMode);
        monitor.addView(monitorTitle);
        FrameLayout meterWell = new FrameLayout(this);
        meterWell.setBackground(Look.shape(Look.WELL, Look.HAIR, 7));
        meter = new MeterView(this);
        meterWell.addView(meter);
        monitor.addView(meterWell, Parts.line(Parts.WRAP, 7));
        LinearLayout tiles = parts.row();
        measuredLufs = parts.readout(tiles, "INTEGRATED", "LUFS", 0);
        measuredPeak = parts.readout(tiles, "TRUE PEAK", "dBTP", 5);
        measuredRange = parts.readout(tiles, "RANGE", "LU", 5);
        monitor.addView(tiles, Parts.line(Parts.WRAP, 7));
        songPlay = parts.button("PLAY SONG", v -> toggleSong());
        Look.type(songPlay, Look.label, 14, Look.AMBER);
        songPlay.setVisibility(View.GONE);
        monitor.addView(songPlay, Parts.line(Look.dp(48), 7));

        // Profile, reference records and target share one compact control rack.
        LinearLayout controls = parts.panel(8, column);
        LinearLayout styleTitle = parts.row();
        styleTitle.addView(parts.label("MASTERING PROFILE"));
        styleTitle.addView(parts.grow());
        styleTitle.addView(parts.text("01  /  STYLE", Look.mono, 10, Look.AMBER_DIM));
        controls.addView(styleTitle);
        styleRow = parts.row();
        controls.addView(styleRow, Parts.line(Look.dp(48), 5));
        genreList = new LinearLayout(this);
        genreList.setOrientation(LinearLayout.VERTICAL);
        genreList.setVisibility(View.GONE);
        controls.addView(genreList, Parts.line(Parts.WRAP, 6));
        blendBox = new LinearLayout(this);
        blendBox.setOrientation(LinearLayout.VERTICAL);
        controls.addView(blendBox, Parts.line(Parts.WRAP, 2));
        strengthRow = new LinearLayout(this);
        strengthRow.setOrientation(LinearLayout.VERTICAL);
        controls.addView(strengthRow, Parts.line(Parts.WRAP, 6));
        referenceLine = parts.text("", Look.body, 11, Look.DIM);
        referenceLine.setSingleLine(true);
        referenceLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout refRow = parts.row();
        refRow.addView(referenceLine, new LinearLayout.LayoutParams(0, Parts.WRAP, 1));
        manageButton = parts.link("MANAGE", v -> toggleShelf());
        Look.type(manageButton, Look.label, 12, Look.AMBER);
        refRow.addView(manageButton, new LinearLayout.LayoutParams(Parts.WRAP, Look.dp(48)));
        controls.addView(refRow, Parts.line(Parts.WRAP, 2));
        shelfList = new LinearLayout(this);
        shelfList.setOrientation(LinearLayout.VERTICAL);
        shelfList.setVisibility(View.GONE);
        controls.addView(shelfList, Parts.line(Parts.WRAP, 0));
        View divider = new View(this);
        divider.setBackgroundColor(Look.HAIR);
        controls.addView(divider, Parts.line(Look.dp(1), 0));

        LinearLayout targetTitle = parts.row();
        targetTitle.addView(parts.label("LOUDNESS TARGET"));
        targetTitle.addView(parts.grow());
        targetTitle.addView(parts.text("02  /  LUFS", Look.mono, 10, Look.AMBER_DIM));
        controls.addView(targetTitle, Parts.line(Parts.WRAP, 7));
        levelRow = parts.row();
        controls.addView(levelRow, Parts.line(Look.dp(48), 5));
        ceilingLine = parts.text("", Look.mono, 11, Look.DIM);
        ceilingLine.setSingleLine(true);
        ceilingLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        controls.addView(ceilingLine, Parts.line(Parts.WRAP, 7));
        View albumRule = new View(this);
        albumRule.setBackgroundColor(Look.HAIR);
        controls.addView(albumRule, Parts.line(Look.dp(1), 7));
        LinearLayout albumRow = parts.row();
        LinearLayout albumText = new LinearLayout(this);
        albumText.setOrientation(LinearLayout.VERTICAL);
        albumText.addView(parts.label("ALBUM MATCH"));
        albumLine = parts.text("", Look.body, 11, Look.DIM);
        albumText.addView(albumLine);
        albumRow.addView(albumText, new LinearLayout.LayoutParams(0, Parts.WRAP, 1));
        albumButton = parts.link("", v -> toggleAlbum());
        Look.type(albumButton, Look.label, 13, Look.AMBER);
        albumRow.addView(albumButton, new LinearLayout.LayoutParams(Parts.WRAP, Look.dp(48)));
        controls.addView(albumRow, Parts.line(Parts.WRAP, 2));
        drawStyles();
        drawLevels();

        // Six hardware-like modules: labels and actual activity LEDs, not false readouts.
        LinearLayout pathPanel = parts.panel(8, column);
        LinearLayout pathTitle = parts.row();
        pathTitle.addView(parts.label("SIGNAL CHAIN"));
        pathTitle.addView(parts.grow());
        pathTitle.addView(parts.text("06 MODULES", Look.mono, 10, Look.AMBER_DIM));
        pathPanel.addView(pathTitle);
        LinearLayout path = parts.row();
        for (int i = 0; i < STAGES.length; i++) {
            LinearLayout module = new LinearLayout(this);
            module.setOrientation(LinearLayout.VERTICAL);
            module.setGravity(Gravity.CENTER);
            module.setBackground(Look.shape(Look.WELL, Look.HAIR, 7));
            module.setPadding(0, Look.dp(4), 0, Look.dp(3));
            modules[i] = module;
            SignalIconView icon = new SignalIconView(this, i);
            module.addView(icon, new LinearLayout.LayoutParams(Parts.MATCH, Look.dp(24)));
            LinearLayout moduleFoot = parts.row();
            moduleFoot.setGravity(Gravity.CENTER);
            View led = new View(this);
            leds[i] = led;
            LinearLayout.LayoutParams dot = new LinearLayout.LayoutParams(Look.dp(8), Look.dp(8));
            dot.rightMargin = Look.dp(3);
            moduleFoot.addView(led, dot);
            TextView shortName = parts.text(STAGES[i], Look.label, 11, Look.MID);
            moduleFoot.addView(shortName);
            module.addView(moduleFoot);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, Look.dp(48), 1);
            if (i > 0) cp.leftMargin = Look.dp(3);
            path.addView(module, cp);
        }
        pathPanel.addView(path, Parts.line(Parts.WRAP, 5));

        masterButton = parts.gold("MASTER IT", v -> { if (rendering) stopRender(); else { askForNotificationsOnce(); master(); } });
        Look.enable(masterButton, false);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(ColorStateList.valueOf(Look.AMBER));
        progress.setVisibility(View.GONE);
        statusLine = parts.text("", Look.body, 13, Look.DIM);
        statusLine.setSingleLine(true);
        statusLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return s;
    }

    private void drawStyles() {
        styleRow.removeAllViews();
        LinearLayout current = parts.row();
        current.setPadding(Look.dp(14), 0, Look.dp(6), 0);
        Look.surface(current, Look.shape(Look.RAISED, Look.AMBER, 9));
        current.setClickable(true);
        current.setContentDescription("Genre");
        current.setOnClickListener(v -> toggleGenres());
        TextView chosen = parts.text(blend != null ? GenreShortcuts.selectionLabel(blend) : style.label, Look.strong, blend != null ? 14 : 16, Look.TEXT);
        chosen.setSingleLine(true);
        chosen.setEllipsize(android.text.TextUtils.TruncateAt.END);
        current.addView(chosen, new LinearLayout.LayoutParams(0, Parts.WRAP, 1));
        ImageView chevron = new ImageView(this);
        chevron.setImageResource(R.drawable.ic_chevron);
        chevron.setRotation(genreList.getVisibility() == View.VISIBLE ? 180 : 0);
        current.addView(chevron, new LinearLayout.LayoutParams(Look.dp(32), Look.dp(32)));
        LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(0, Look.dp(48), 1);
        wide.setMargins(Look.dp(3), 0, Look.dp(3), 0);
        styleRow.addView(current, wide);
        Button ref = parts.link("ADD RECORD", v -> pick(PICK_REFERENCE));
        Look.type(ref, Look.label, 12, Look.AMBER);
        ref.setLetterSpacing(0.01f);
        styleRow.addView(ref, new LinearLayout.LayoutParams(Look.dp(81), Look.dp(48)));

        genreList.removeAllViews();
        if (!addingGenre) {
            Button shortcuts = parts.link("ERA & GENRE SHORTCUTS", v -> chooseGenreShortcut());
            Look.type(shortcuts, Look.label, 12, Look.AMBER);
            shortcuts.setContentDescription("Era and genre starting blends");
            genreList.addView(shortcuts, Parts.line(Look.dp(48), 0));
        }
        if (addingGenre) {
            TextView hint = parts.text("Pick a genre to blend with " + style.label, Look.body, 13, Look.AMBER);
            hint.setPadding(Look.dp(3), Look.dp(2), 0, Look.dp(4));
            genreList.addView(hint, Parts.line(Parts.WRAP, 0));
        }
        LinearLayout r = null;
        int inRow = 0;
        for (final Target.Style pick : Target.Style.values()) {
            String family = familyStarting(pick);
            if (family != null) {
                fillRow(r, inRow);
                TextView heading = parts.text(family, Look.label, 11, Look.DIM);
                heading.setLetterSpacing(0.08f);
                heading.setPadding(Look.dp(3), Look.dp(family.equals("COUNTRY AND ROOTS") ? 2 : 8), 0, Look.dp(3));
                genreList.addView(heading, Parts.line(Parts.WRAP, 0));
                r = null;
            }
            if (r == null || inRow == 3) {
                r = parts.row();
                genreList.addView(r, Parts.line(Look.dp(40), 4));
                inRow = 0;
            }
            boolean inBlend = blend != null && blend.styles().contains(pick);
            Button b = parts.segment(pick.label, pick == style || inBlend, Look.strong, v -> {
                if (addingGenre) { addGenre(pick); return; }
                if (blend != null) { replacePrimary(pick); return; }
                style = pick;
                applyAuto();
                drawStems();
                getSharedPreferences("choices", MODE_PRIVATE).edit().putString("style", pick.name()).apply();
                genreList.setVisibility(View.GONE);
                drawStyles();
                refreshReferences();
            });
            Look.type(b, Look.strong, 12, pick == style || inBlend ? Look.BG : Look.TEXT);
            b.setPadding(0, 0, 0, 0);
            b.setMinimumHeight(0);
            b.setMinHeight(0);
            b.setMaxLines(1);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, Look.dp(40), 1);
            size.setMargins(Look.dp(3), 0, Look.dp(3), 0);
            r.addView(b, size);
            inRow++;
        }
        fillRow(r, inRow);
        drawBlend();
    }

    // Genre blend ------------------------------------------------------------------------------------

    private LinearLayout blendBox;
    private boolean addingGenre;

    /** The genres in use: the blend, or the one genre at 100%. */
    private static GenreBlend selection() { return blend != null ? blend : GenreBlend.single(style); }

    private void saveGenres() {
        getSharedPreferences("choices", MODE_PRIVATE).edit().putString("style", style.name()).putString("blend", blend == null ? "" : blend.store()).apply();
    }

    /** Sets the genres and weights; one genre goes back to the plain single-genre choice. */
    private void setGenres(List<Target.Style> styles, double[] weights) {
        Target.Style primary = styles.get(0);
        double sum = 0;
        for (double w : weights) sum += w;
        blend = styles.size() > 1 ? new GenreBlend(styles, sum > 0 ? weights : GenreBlend.defaults(styles.size())) : null;
        boolean primaryChanged = primary != style;
        style = primary;
        if (primaryChanged) { applyAuto(); drawStems(); refreshReferences(); }
        saveGenres();
        drawStyles();
    }

    /** User-selected shortcuts only: select the same three genres and weights as a manual blend. */
    private void chooseGenreShortcut() {
        if (working || addingGenre) return;
        final GenreShortcuts[] options = GenreShortcuts.values();
        final CharSequence[] labels = new CharSequence[options.length];
        for (int i = 0; i < options.length; i++) labels[i] = options[i].menuLabel();
        new android.app.AlertDialog.Builder(this)
                .setTitle("Starting blends (not measured presets)")
                .setItems(labels, (dialog, which) -> {
                    if (working || addingGenre) return;
                    GenreBlend selected = options[which].blend();
                    addingGenre = false;
                    genreList.setVisibility(View.GONE);
                    setGenres(selected.styles(), selected.weights());
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void startAdding() {
        if (selection().size() >= GenreBlend.MOST) { Toast.makeText(this, "Up to three genres", Toast.LENGTH_SHORT).show(); return; }
        addingGenre = true;
        genreList.setVisibility(View.VISIBLE);
        drawStyles();
    }

    private void addGenre(Target.Style pick) {
        List<Target.Style> st = new ArrayList<>(selection().styles());
        if (st.contains(pick)) { Toast.makeText(this, pick.label + " is already in the blend", Toast.LENGTH_SHORT).show(); return; }
        addingGenre = false;
        genreList.setVisibility(View.GONE);
        st.add(pick);
        setGenres(st, GenreBlend.defaults(st.size()));
    }

    /** A tap on the genre list with a blend: that genre becomes the primary (swapping places if it is already in). */
    private void replacePrimary(Target.Style pick) {
        List<Target.Style> st = new ArrayList<>(blend.styles());
        double[] w = blend.weights();
        int at = st.indexOf(pick);
        if (at > 0) { st.set(at, st.get(0)); st.set(0, pick); double t = w[at]; w[at] = w[0]; w[0] = t; }
        else if (at < 0) st.set(0, pick);
        genreList.setVisibility(View.GONE);
        setGenres(st, w);
    }

    private void makePrimary(int i) {
        if (i == 0) return;
        List<Target.Style> st = new ArrayList<>(blend.styles());
        double[] w = blend.weights();
        Target.Style s = st.remove(i);
        st.add(0, s);
        double wi = w[i];
        System.arraycopy(w, 0, w, 1, i);
        w[0] = wi;
        setGenres(st, w);
    }

    private void removeGenre(int i) {
        List<Target.Style> st = new ArrayList<>(blend.styles());
        double[] w = blend.weights();
        st.remove(i);
        double[] rest = new double[st.size()];
        for (int k = 0, j = 0; k < w.length; k++) if (k != i) rest[j++] = w[k];
        setGenres(st, rest);
    }

    private void drawBlend() {
        blendBox.removeAllViews();
        if (blend == null) {
            Button add = parts.link("BLEND WITH ANOTHER GENRE", v -> startAdding());
            Look.type(add, Look.label, 12, Look.AMBER);
            add.setLetterSpacing(0.01f);
            add.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
            blendBox.addView(add, Parts.line(Look.dp(48), 0));
            return;
        }
        int[] pct = blend.percents();
        LinearLayout chips = parts.row();
        for (int i = 0; i < blend.size(); i++) {
            final int at = i;
            Target.Style st = blend.style(i);
            Button chip = parts.segment(st.label + " " + pct[i] + "%", i == 0, Look.strong, v -> makePrimary(at));
            Look.type(chip, Look.strong, 12, i == 0 ? Look.BG : Look.TEXT);
            chip.setMaxLines(1);
            chip.setPadding(Look.dp(4), 0, Look.dp(4), 0);
            chip.setContentDescription((i == 0 ? "Primary genre " : "Make primary ") + st.label);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, Look.dp(48), 1);
            size.setMargins(Look.dp(3), 0, 0, 0);
            chips.addView(chip, size);
            Button x = parts.link("\u00D7", v -> removeGenre(at));
            Look.type(x, Look.strong, 16, Look.DIM);
            x.setContentDescription("Remove " + st.label);
            chips.addView(x, new LinearLayout.LayoutParams(Look.dp(48), Look.dp(48)));
        }
        if (blend.size() < GenreBlend.MOST) {
            Button plus = parts.link("+", v -> startAdding());
            Look.type(plus, Look.strong, 18, Look.AMBER);
            plus.setContentDescription("Add a genre to the blend");
            chips.addView(plus, new LinearLayout.LayoutParams(Look.dp(48), Look.dp(48)));
        }
        blendBox.addView(chips, Parts.line(Look.dp(48), 0));

        LinearLayout presets = parts.row();
        GenreBlend.Preset now = GenreBlend.presetOf(blend.weights());
        for (final GenreBlend.Preset p : GenreBlend.Preset.values()) {
            Button b = parts.segment(p.label, p == now, Look.strong, v -> {
                if (p != GenreBlend.Preset.CUSTOM) setGenres(blend.styles(), GenreBlend.preset(p, blend.size(), blend.weights()));
            });
            Look.type(b, Look.strong, 12, p == now ? Look.BG : Look.TEXT);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, Look.dp(48), 1);
            size.setMargins(Look.dp(3), 0, Look.dp(3), 0);
            presets.addView(b, size);
        }
        blendBox.addView(presets, Parts.line(Look.dp(48), 6));

        if (blend.size() == 2) {
            final TextView balance = parts.text(blend.style(0).label + " " + pct[0] + "  \u00B7  " + blend.style(1).label + " " + pct[1], Look.mono, 12, Look.DIM);
            blendBox.addView(balance, Parts.line(Parts.WRAP, 6));
            android.widget.SeekBar bar = new android.widget.SeekBar(this);
            bar.setMax(100);
            bar.setProgress(pct[0]);
            bar.setContentDescription("Blend balance");
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Look.AMBER));
            bar.setThumbTintList(android.content.res.ColorStateList.valueOf(Look.AMBER));
            bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(android.widget.SeekBar sb, int p, boolean user) {
                    if (user) balance.setText(blend.style(0).label + " " + p + "  \u00B7  " + blend.style(1).label + " " + (100 - p));
                }
                @Override public void onStartTrackingTouch(android.widget.SeekBar sb) { }
                @Override public void onStopTrackingTouch(android.widget.SeekBar sb) {
                    int p = sb.getProgress();
                    setGenres(blend.styles(), new double[]{p / 100.0, (100 - p) / 100.0});
                }
            });
            blendBox.addView(bar, Parts.line(Look.dp(48), 2));
        } else {
            for (int i = 0; i < blend.size(); i++) {
                final int at = i;
                LinearLayout row = parts.row();
                row.addView(parts.text(blend.style(i).label, Look.body, 13, Look.TEXT), new LinearLayout.LayoutParams(0, Parts.WRAP, 1));
                Button less = parts.link("\u2212", v -> setGenres(blend.styles(), GenreBlend.adjust(blend.weights(), at, blend.weight(at) - 0.05)));
                less.setContentDescription("Less " + blend.style(i).label);
                Look.type(less, Look.strong, 16, Look.AMBER);
                row.addView(less, new LinearLayout.LayoutParams(Look.dp(48), Look.dp(48)));
                TextView value = parts.text(pct[i] + "%", Look.mono, 13, Look.TEXT);
                value.setGravity(android.view.Gravity.CENTER);
                row.addView(value, new LinearLayout.LayoutParams(Look.dp(48), Parts.WRAP));
                Button more = parts.link("+", v -> setGenres(blend.styles(), GenreBlend.adjust(blend.weights(), at, blend.weight(at) + 0.05)));
                more.setContentDescription("More " + blend.style(i).label);
                Look.type(more, Look.strong, 16, Look.AMBER);
                row.addView(more, new LinearLayout.LayoutParams(Look.dp(48), Look.dp(48)));
                blendBox.addView(row, Parts.line(Look.dp(48), 2));
            }
        }

        GenreBlend.Compatibility c = blend.compatibility(commercial);
        String words = c == null ? "" : c.words + (c.words.startsWith("Compatible") ? "" : ": " + c.a.label + " and " + c.b.label + " differ most in the " + c.mostDifferent);
        if (GenreShortcuts.matching(blend) != null)
            words += (words.isEmpty() ? "" : ". ") + "Starting blend only; not a measured era target.";
        if (!shelfRecords().isEmpty() || !albumRecords().isEmpty()) words += (words.isEmpty() ? "" : ". ") + "Reference records set the tone while they are in use; the blend applies when they are cleared.";
        TextView note = parts.text(words, Look.body, 12, c != null && c.words.startsWith("Significant") ? Look.AMBER : Look.DIM);
        blendBox.addView(note, Parts.line(Parts.WRAP, 4));
    }

    /** Keeps a short last row from stretching across the screen. */
    private void fillRow(LinearLayout row, int used) {
        if (row == null || used == 0) return;
        for (int i = used; i < 3; i++) {
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, Look.dp(40), 1);
            size.setMargins(Look.dp(3), 0, Look.dp(3), 0);
            row.addView(new View(this), size);
        }
    }

    private static String familyStarting(Target.Style s) {
        switch (s) {
            case COUNTRY: return "COUNTRY AND ROOTS";
            case ROCK: return "ROCK";
            case POP: return "POP AND DANCE";
            case RNB_SOUL: return "SOUL AND URBAN";
            case JAZZ: return "OTHER";
            default: return null;
        }
    }

    /** How firmly the tone moves, and whether the two clean-up stages run. */
    private void drawStrength() {
        strengthRow.removeAllViews();
        LinearLayout tone = parts.row(), clean = parts.row();
        tone.addView(parts.segment("Gentle", !commercial, Look.strong, v -> setChoice("commercial", false)));
        tone.addView(parts.segment("Commercial", commercial, Look.strong, v -> setChoice("commercial", true)));
        clean.addView(parts.segment("Clean-up on", cleanUpOn, Look.strong, v -> setChoice("cleanUp", true)));
        clean.addView(parts.segment("Clean-up off", !cleanUpOn, Look.strong, v -> setChoice("cleanUp", false)));
        LinearLayout keep = parts.row(), protect = parts.row(), restore = parts.row(), checks = parts.row(), which = parts.row();
        for (String t : new String[]{"Clean", "Warm", "Punch", "Yours"}) {
            final String name = t;
            which.addView(parts.segment((takesOff.contains(t) ? "No " : "") + t, !takesOff.contains(t), Look.strong, v -> toggleTake(name)));
        }
        keep.addView(parts.segment("Preserve take off", !preserveOn, Look.strong, v -> setChoice("preserveTake", false)));
        keep.addView(parts.segment("Preserve take on", preserveOn, Look.strong, v -> setChoice("preserveTake", true)));
        boolean auto = protectOn && !forceProtectOn;
        protect.addView(parts.segment("Mastered: as usual", !protectOn && !forceProtectOn, Look.strong, v -> { setChoice("forceProtect", false); setChoice("protectMastered", false); }));
        protect.addView(parts.segment("Mastered: auto", auto, Look.strong, v -> { setChoice("forceProtect", false); setChoice("protectMastered", true); }));
        protect.addView(parts.segment("Mastered: always", forceProtectOn, Look.strong, v -> { setChoice("protectMastered", true); setChoice("forceProtect", true); }));
        restore.addView(parts.segment("Restoration: " + restorationLabel(restorationNow) + " (tap to change)", true, Look.strong, v -> cycleRestoration()));
        checks.addView(parts.segment("Full codec check on", fullCodecOn, Look.strong, v -> setChoice("fullCodec", true)));
        checks.addView(parts.segment("Off (12 s only)", !fullCodecOn, Look.strong, v -> setChoice("fullCodec", false)));
        checks.addView(parts.segment("Inspect source", false, Look.strong, v -> inspectSource()));
        strengthRow.addView(tone, Parts.line(Look.dp(48), 0));
        strengthRow.addView(clean, Parts.line(Look.dp(48), 6));
        strengthRow.addView(keep, Parts.line(Look.dp(48), 6));
        strengthRow.addView(protect, Parts.line(Look.dp(48), 6));
        strengthRow.addView(which, Parts.line(Look.dp(48), 6));
        strengthRow.addView(restore, Parts.line(Look.dp(48), 6));
        strengthRow.addView(checks, Parts.line(Look.dp(48), 6));
    }

    private LinearLayout flacRow;
    private TextView flacNote;

    /** Delivery selection changes files only, never the master or streaming diagnostics. */
    private void drawExportFormat() {
        flacRow.removeAllViews();
        flacRow.addView(parts.segment("FLAC", exportFormat == ExportFormat.FLAC, Look.strong,
                v -> setExportFormat(ExportFormat.FLAC)));
        flacRow.addView(parts.segment("WAV", exportFormat == ExportFormat.WAV, Look.strong,
                v -> setExportFormat(ExportFormat.WAV)));
        flacRow.addView(parts.segment("WAV + FLAC", exportFormat == ExportFormat.BOTH, Look.strong,
                v -> setExportFormat(ExportFormat.BOTH)));
        flacNote.setText(exportFormat.explanation());
    }

    private void setExportFormat(ExportFormat format) {
        if (saving) return; // Do not change a delivery choice midway through an export.
        exportFormat = format;
        getSharedPreferences("choices", MODE_PRIVATE).edit()
                .putString("exportFormat", format.name()).apply();
        drawExportFormat();
    }

    private void setChoice(String key, boolean on) {
        if (key.equals("commercial")) commercial = on;
        else if (key.equals("preserveTake")) preserveOn = on;
        else if (key.equals("protectMastered")) protectOn = on;
        else if (key.equals("forceProtect")) forceProtectOn = on;
        else if (key.equals("fullCodec")) fullCodecOn = on;
        else cleanUpOn = on;
        getSharedPreferences("choices", MODE_PRIVATE).edit().putBoolean(key, on).apply();
        drawStrength();
    }

    /** v0.9.1: render only the takes wanted. At least one take (or Preserve) always stays on. */
    private void toggleTake(String t) {
        java.util.Set<String> next = new java.util.HashSet<>(takesOff);
        if (!next.remove(t)) next.add(t);
        int left = 0;
        for (String x : new String[]{"Clean", "Warm", "Punch"}) if (!next.contains(x)) left++;
        if (left == 0 && !preserveOn) { Toast.makeText(this, "Keep at least one of Clean, Warm and Punch, or switch Preserve on", Toast.LENGTH_SHORT).show(); return; }
        takesOff.clear(); takesOff.addAll(next);
        getSharedPreferences("choices", MODE_PRIVATE).edit().putStringSet("takesOff", new java.util.HashSet<>(next)).apply();
        drawStrength();
    }

    private static String restorationLabel(Engineer.Restoration r) {
        switch (r) { case OFF: return "off"; case CONSERVATIVE: return "conservative"; case BALANCED: return "balanced"; case INTENSIVE: return "intensive"; default: return "as before"; }
    }

    /** v0.9.1: as before (v0.8.8, identical), off, conservative, balanced, intensive. */
    private void cycleRestoration() {
        Engineer.Restoration[] all = Engineer.Restoration.values();
        restorationNow = all[(restorationNow.ordinal() + 1) % all.length];
        getSharedPreferences("choices", MODE_PRIVATE).edit().putString("restoration", restorationNow.name()).apply();
        drawStrength();
    }

    /**
     * v0.9.2 Audio Forensics Inspector: measures the current song (read-only, non-destructive) and the tags its file
     * declares, and shows the findings in expandable sections. It never infers who or what made the recording, or a
     * watermark, and never feeds the mastering chain. Results are cached per file, so reopening costs nothing.
     */
    private static final java.util.Map<String, Forensics.Report> inspected = new java.util.LinkedHashMap<String, Forensics.Report>(8, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Forensics.Report> e) { return size() > 6; }
    };
    private static String inspectKey(File f, Uri u) { return f != null && f.isFile() ? f.getPath() + "|" + f.length() + "|" + f.lastModified() : String.valueOf(u); }

    private void inspectSource() {
        final File src = sessionDir == null ? null : new File(sessionDir, "source.wav");
        final Uri from = songUri;
        if ((src == null || !src.isFile()) && from == null) { Toast.makeText(this, "Open or master a song first", Toast.LENGTH_SHORT).show(); return; }
        final String key = inspectKey(src, from);
        final Forensics.Report cached;
        synchronized (inspected) { cached = inspected.get(key); }
        if (cached == null) Toast.makeText(this, "Inspecting the source…", Toast.LENGTH_SHORT).show();
        worker.execute(() -> {
            Forensics.Report r = cached; String error = null;
            if (r == null) try {
                SourceInfo info = new SourceInfo();
                boolean fromOriginal = !(src != null && src.isFile());
                Audio a = fromOriginal ? Decoder.open(app, from, info) : Wav.read(src);
                Forensics.Container original = from == null ? null : readContainer(from);
                r = Forensics.inspect(a, original, fromOriginal ? info : null);
                r.source = "Source";
                synchronized (inspected) { inspected.put(key, r); }
            } catch (Throwable e) {
                error = "The inspector could not run: " + (e instanceof OutOfMemoryError ? "not enough memory" : e.getMessage());
            }
            final Forensics.Report shown = r; final String err = error;
            main.post(() -> ui(a -> {
                if (shown == null) { new android.app.AlertDialog.Builder(a).setTitle("Audio Forensics Inspector").setMessage(err).setPositiveButton("Close", null).show(); return; }
                InspectorView.Compare cmp = takeFiles().isEmpty() ? null : into -> compareTakes(shown, into);
                new android.app.AlertDialog.Builder(a).setTitle("Audio Forensics Inspector").setView(InspectorView.build(a, shown, cmp)).setPositiveButton("Close", null).show();
            }));
        });
    }

    /** Clean and Preserve takes of the current round, when they exist (Source vs Clean vs Preserve). */
    private static java.util.Map<String, File> takeFiles() {
        java.util.Map<String, File> m = new java.util.LinkedHashMap<>();
        for (String want : new String[]{"Clean", "Preserve"})
            for (Item i : items) if (!i.earlier && i.files != null && i.files.length > 0 && i.files[0].isFile() && i.name.startsWith(want)) { m.put(i.name, i.files[0]); break; }
        return m;
    }

    private void compareTakes(Forensics.Report source, android.widget.LinearLayout into) {
        final java.util.Map<String, File> takes = takeFiles();
        into.addView(InspectorView.text(this, "Measuring the takes…", 13, Look.DIM));
        worker.execute(() -> {
            java.util.Map<String, Forensics.Report> all = new java.util.LinkedHashMap<>();
            all.put("Source", source);
            String error = null;
            for (java.util.Map.Entry<String, File> t : takes.entrySet()) {
                String key = inspectKey(t.getValue(), null);
                Forensics.Report r; synchronized (inspected) { r = inspected.get(key); }
                if (r == null) try { r = Forensics.inspect(Wav.read(t.getValue()), null); r.source = t.getKey(); synchronized (inspected) { inspected.put(key, r); } }
                catch (Throwable e) { error = t.getKey() + ": " + (e instanceof OutOfMemoryError ? "not enough memory" : e.getMessage()); continue; }
                all.put(t.getKey(), r);
            }
            final Forensics.Section sec = Forensics.compare(all); final String err = error;
            main.post(() -> {
                into.removeAllViews();
                into.addView(InspectorView.section(this, sec, true));
                if (err != null) into.addView(InspectorView.text(this, "Not measured: " + err, 13, Look.DIM));
            });
        });
    }

    /** The first 4 MB of the original file, under its own extension, so its declared tags can be read. */
    /**
     * The original file's first 4 MB and last 2 MB, read once through the stream (nothing is written or kept): enough
     * for the WAV/FLAC header, its tags and Content Credentials chunks at either end.
     */
    private static Forensics.Container readContainer(Uri uri) throws IOException {
        byte[] head = new byte[Forensics.Container.HEAD], ring = new byte[Forensics.Container.TAIL];
        long total = 0; int h = 0;
        try (java.io.InputStream in = app.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("the file could not be opened");
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) {
                for (int i = 0; i < n; i++) { if (h < head.length) head[h++] = b[i]; ring[(int) ((total + i) % ring.length)] = b[i]; }
                total += n;
            }
        }
        int tl = (int) Math.max(0, Math.min(ring.length, total - h));
        byte[] tail = new byte[tl];
        for (int i = 0; i < tl; i++) tail[i] = ring[(int) ((total - tl + i) % ring.length)];
        String name = String.valueOf(uri.getLastPathSegment());
        return new Forensics.Container(java.util.Arrays.copyOf(head, h), tail, total, name);
    }

    /** Opens the list with the top of it in view, clear of the master button. */
    private void toggleGenres() {
        boolean open = genreList.getVisibility() != View.VISIBLE;
        if (!open) addingGenre = false;
        genreList.setVisibility(open ? View.VISIBLE : View.GONE);
        drawStyles();
        if (open) main.postDelayed(this::showSettings, 80);
    }

    private static boolean hasSource() { return songUri != null || stemSet != null || savedSource(); }

    /** The copy of the song kept with the last masters, usable when the original file has gone. */
    private static boolean savedSource() {
        return sessionDir != null && song != null && song.equals(masteredSong) && new File(sessionDir, "source.wav").isFile();
    }

    // Stems ------------------------------------------------------------------

    private void buildStems() {
        LinearLayout box = parts.panel(8, column);
        LinearLayout head = parts.row();
        head.addView(parts.label("STEMS"));
        head.addView(parts.grow());
        stemLoad = parts.link("LOAD STEMS", v -> stemAction());
        Look.type(stemLoad, Look.label, 13, Look.AMBER);
        head.addView(stemLoad, new LinearLayout.LayoutParams(Parts.WRAP, Look.dp(48)));
        box.addView(head);
        stemHint = parts.text("", Look.body, 11, Look.DIM);
        box.addView(stemHint);
        stemAdjust = parts.link("ADJUST MYSELF", v -> {
            stemManual = !stemManual;
            applyAuto();
            keepStems();
            drawStems();
        });
        Look.type(stemAdjust, Look.label, 13, Look.AMBER);
        box.addView(stemAdjust, Parts.line(Look.dp(48), 0));
        stemRows = new LinearLayout(this);
        stemRows.setOrientation(LinearLayout.VERTICAL);
        box.addView(stemRows, Parts.line(Parts.WRAP, 5));
        stemTransport = parts.row();
        stemSeek = new SeekBar(this);
        stemSeek.setMax(1000);
        stemSeek.setProgressTintList(ColorStateList.valueOf(Look.AMBER));
        stemSeek.setThumbTintList(ColorStateList.valueOf(Look.AMBER));
        stemSeek.setContentDescription("Position in the stems");
        stemSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int value, boolean byUser) {
                if (byUser && stemSet != null) stemTime.setText(clock(value / 1000.0 * stemSet.seconds()) + " / " + clock(stemSet.seconds()));
            }
            @Override public void onStartTrackingTouch(SeekBar b) { stemSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar b) {
                stemSeeking = false;
                stemFrom = b.getProgress() / 1000.0;
                if (stemPlayer != null) stemPlayer.seekTo(stemFrom);
            }
        });
        stemTransport.addView(stemSeek, new LinearLayout.LayoutParams(0, Look.dp(48), 1));
        stemTime = parts.text("", Look.mono, 11, Look.DIM);
        stemTransport.addView(stemTime);
        box.addView(stemTransport);
    }

    private void stemAction() {
        if (working || stemBusy) return;
        if (stemSet == null) { pick(PICK_STEMS); return; }
        clearStems();
        song = "song";
        titleNow = null;
        fillTitle();
        songName.setText("No song loaded");
        songAction.setText("Load");
        setMeta("Choose an audio file");
        clearMeasured();
        measuredNow = null;
        Look.enable(masterButton, false);
    }

    /** Back to working from a song. The copied stems go, as they are large. */
    private void clearStems() {
        stopSong();
        stemSet = null;
        stemFrom = 0;
        forgetBalance();
        getSharedPreferences("choices", MODE_PRIVATE).edit().remove("stems").remove("stemDb").remove("stemMute").remove("stemManual").apply();
        worker.execute(() -> deleteAll(new File(app.getExternalFilesDir(null), "stems")));
        drawStems();
    }

    private static void forgetBalance() {
        stemManual = false;
        stemReading = null;
        stemAuto = null;
        stemRide = null;
    }

    /** Takes up the app's own balance, unless Dennis has taken over. */
    private static void applyAuto() {
        if (stemManual || stemReading == null) return;
        stemAuto = Stems.decide(stemReading, style);
        System.arraycopy(stemAuto.levelDb, 0, stemDb, 0, Stems.COUNT);
        java.util.Arrays.fill(stemMute, false);
        java.util.Arrays.fill(stemSolo, false);
        stemRide = stemAuto.rideDb;
        if (stemPlayer != null) stemPlayer.setGains(stemGains(), stemRide);
    }

    private void drawStems() {
        boolean on = stemSet != null;
        stemLoad.setText(on ? "CLEAR" : "LOAD STEMS");
        String treated = "Vocals and other instruments are cleaned on their own. Drums and bass are left alone.";
        stemHint.setText(!on ? "Use the files from Stem Studio: its ZIP, or all the WAVs."
                : stemManual ? treated + " Small moves work best, as each stem holds traces of the others."
                : stemAuto == null ? "Working out the balance"
                : "Auto balance: " + stemAuto.words() + ". " + treated);
        stemAdjust.setText(stemManual ? "BACK TO AUTO" : "ADJUST MYSELF");
        stemAdjust.setVisibility(on ? View.VISIBLE : View.GONE);
        stemRows.removeAllViews();
        stemRows.setVisibility(on && stemManual ? View.VISIBLE : View.GONE);
        stemTransport.setVisibility(on ? View.VISIBLE : View.GONE);
        if (!on) return;
        stemTime.setText(clock(stemFrom * stemSet.seconds()) + " / " + clock(stemSet.seconds()));
        stemSeek.setProgress((int) (stemFrom * 1000));
        if (!stemManual) return;
        for (int i = 0; i < Stems.COUNT; i++) {
            if (stemSet.has(i)) stemRows.addView(stemRow(i), Parts.line(Look.dp(50), 0));
        }
    }

    private LinearLayout stemRow(int part) {
        final String name = Stems.NAMES[part];
        LinearLayout row = parts.row();
        TextView label = parts.text(name, Look.strong, 13, stemMute[part] ? Look.DIM : Look.TEXT);
        label.setSingleLine(true);
        row.addView(label, new LinearLayout.LayoutParams(0, Parts.WRAP, 1));
        row.addView(stemKey("S", name + " solo, for listening only", stemSolo[part], v -> {
            stemSolo[part] = !stemSolo[part];
            stemsChanged();
        }));
        row.addView(stemKey("M", "Mute " + name + ", also in the master", stemMute[part], v -> {
            stemMute[part] = !stemMute[part];
            stemsChanged();
        }));
        row.addView(stemKey("\u2212", name + " down", false, v -> stemNudge(part, -0.5)));
        Button value = parts.link(String.format(Locale.US, "%+.1f", stemDb[part]), v -> {
            stemDb[part] = 0;
            stemsChanged();
        });
        Look.type(value, Look.mono, 12, Look.AMBER);
        value.setLetterSpacing(0);
        value.setPadding(0, 0, 0, 0);
        value.setContentDescription(name + " level in dB. Tap to reset");
        row.addView(value, new LinearLayout.LayoutParams(Look.dp(48), Look.dp(48)));
        row.addView(stemKey("+", name + " up", false, v -> stemNudge(part, 0.5)));
        return row;
    }

    private Button stemKey(String text, String description, boolean on, View.OnClickListener click) {
        Button b = parts.segment(text, on, Look.strong, click);
        b.setPadding(0, 0, 0, 0);
        b.setContentDescription(description);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Look.dp(48), Look.dp(48));
        p.leftMargin = Look.dp(2);
        b.setLayoutParams(p);
        return b;
    }

    private void stemNudge(int part, double db) {
        stemDb[part] = Math.max(-Stems.REACH_DB, Math.min(Stems.REACH_DB, stemDb[part] + db));
        stemsChanged();
    }

    private void stemsChanged() {
        keepStems();
        if (stemPlayer != null) stemPlayer.setGains(stemGains(), stemRide);
        drawStems();
    }

    private static void keepStems() {
        StringBuilder db = new StringBuilder(), mute = new StringBuilder();
        for (int i = 0; i < Stems.COUNT; i++) {
            db.append(i == 0 ? "" : ",").append(stemDb[i]);
            mute.append(stemMute[i] ? '1' : '0');
        }
        app.getSharedPreferences("choices", MODE_PRIVATE).edit().putString("stems", song)
                .putString("stemDb", db.toString()).putString("stemMute", mute.toString()).putBoolean("stemManual", stemManual).apply();
    }

    /** Stems survive the app closing, with their balance. */
    private void restoreStems() {
        SharedPreferences p = getSharedPreferences("choices", MODE_PRIVATE);
        String title = p.getString("stems", null);
        if (title == null) return;
        try {
            stemSet = Stems.open(stemFiles(new File(app.getExternalFilesDir(null), "stems")));
            String[] db = p.getString("stemDb", "0,0,0,0").split(",");
            String mute = p.getString("stemMute", "0000");
            for (int i = 0; i < Math.min(db.length, mute.length()); i++) { stemDb[i] = Double.parseDouble(db[i]); stemMute[i] = mute.charAt(i) == '1'; }
            stemManual = p.getBoolean("stemManual", false);
            song = title;
            songUri = null;
            songAction.setText("Change");
            Look.enable(masterButton, true);
        } catch (IOException | RuntimeException e) {
            stemSet = null;
        }
    }

    private static File[] stemFiles(File dir) {
        File[] files = new File[Stems.COUNT];
        for (int i = 0; i < Stems.COUNT; i++) {
            File f = new File(dir, Stems.NAMES[i] + ".wav");
            files[i] = i < Stems.CORE || f.exists() ? f : null;
        }
        return files;
    }

    /** What the stems should play at now. A solo silences the rest, but only while listening. */
    private static float[] stemGains() {
        boolean solo = false;
        for (boolean s : stemSolo) solo |= s;
        float[] g = new float[Stems.COUNT];
        for (int i = 0; i < Stems.COUNT; i++) {
            boolean heard = solo ? stemSolo[i] : !stemMute[i];
            g[i] = heard ? (float) Math.pow(10, stemDb[i] / 20) : 0;
        }
        return g;
    }

    private void startStems() {
        player.pause();
        StemPlayer sp = new StemPlayer(stemSet, stemGains(), stemRide, stemFrom, () -> main.post(() -> {
            stopSong();
            stemFrom = 0;
            ui(MainActivity::drawStems);
        }));
        stemPlayer = sp;
        sp.start();
        followStems();
    }

    private void followStems() {
        songPlay.setText("STOP STEMS");
        meter.setLive(new MeterView.Live() {
            @Override public boolean on() { return stemPlayer != null; }
            @Override public float light() { StemPlayer sp = stemPlayer; return sp == null ? -24 : sp.levelDb(); }
            @Override public float lufs() { StemPlayer sp = stemPlayer; return sp == null ? Float.NaN : sp.lufs(); }
        });
    }

    private void importStems(List<Uri> uris) {
        if (uris.isEmpty() || working || stemBusy) return;
        stopSong();
        stemBusy = true;
        status("Bringing in the stems");
        worker.execute(() -> {
            File base = app.getExternalFilesDir(null), fresh = new File(base, "stems_new"), home = new File(base, "stems");
            try {
                deleteAll(fresh);
                fresh.mkdirs();
                File[] places = new File[Stems.COUNT];
                for (int i = 0; i < Stems.COUNT; i++) places[i] = new File(fresh, Stems.NAMES[i] + ".wav");
                String[] title = {null};
                for (Uri uri : uris) copyStems(uri, places, title);
                for (int i = 0; i < Stems.CORE; i++) {
                    if (!places[i].exists()) throw new IOException("The " + Stems.NAMES[i] + " stem is missing. Pick them all, or the ZIP");
                }
                Stems.open(stemFiles(fresh));
                deleteAll(home);
                if (!fresh.renameTo(home)) throw new IOException("Could not keep the stems");
                final Stems.Set set = Stems.open(stemFiles(home));
                final String name = title[0];
                main.post(() -> {
                    stemBusy = false;
                    stemSet = set;
                    songUri = null;
                    song = name;
                    stemFrom = 0;
                    forgetBalance();
                    java.util.Arrays.fill(stemDb, 0);
                    java.util.Arrays.fill(stemMute, false);
                    java.util.Arrays.fill(stemSolo, false);
                    statusNow = "Stems loaded. Press Master It when ready.";
                    keepStems();
                    ui(a -> {
                        a.statusLine.setText(statusNow);
                        a.songName.setText(song);
                        titleNow = null;
                        a.fillTitle();
                        a.songAction.setText("Change");
                        Look.enable(a.masterButton, true);
                        a.resetPath(false);
                        a.drawStems();
                        a.measureStems();
                    });
                });
            } catch (Throwable e) {
                deleteAll(fresh);
                final String why = e instanceof java.util.zip.ZipException ? "That ZIP could not be read" : String.valueOf(e.getMessage());
                main.post(() -> { stemBusy = false; status(why); });
            }
        });
    }

    /** Copies one picked WAV, or everything useful from a picked ZIP, under plain names. */
    private static void copyStems(Uri uri, File[] files, String[] title) throws IOException {
        try (InputStream raw = app.getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new IOException("Could not open that file");
            java.io.BufferedInputStream in = new java.io.BufferedInputStream(raw, 1 << 16);
            in.mark(4);
            int first = in.read(), second = in.read();
            in.reset();
            if (first == 'P' && second == 'K') {
                java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(in);
                java.util.zip.ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    String name = entry.getName();
                    name = name.substring(name.lastIndexOf('/') + 1);
                    if (entry.isDirectory() || !name.toLowerCase(Locale.US).endsWith(".wav")) continue;
                    int part = Stems.partOf(name);
                    if (part < 0) continue;
                    if (title[0] == null) title[0] = Stems.titleOf(name);
                    copyStream(zip, files[part]);
                }
            } else {
                String name = displayName(uri);
                int part = Stems.partOf(name);
                if (part < 0) throw new IOException(name + " does not say which stem it is");
                if (title[0] == null) title[0] = Stems.titleOf(name);
                copyStream(in, files[part]);
            }
        }
    }

    private static void copyStream(InputStream in, File to) throws IOException {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(to)) {
            byte[] b = new byte[1 << 16];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
    }

    private static String displayName(Uri uri) {
        try (Cursor c = app.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) return c.getString(i);
            }
        } catch (RuntimeException ignored) { }
        String last = uri.getLastPathSegment();
        return last == null ? "stem" : last.substring(last.lastIndexOf('/') + 1);
    }

    /** The flat sum is the song as it came, so the numbers here are the source's. */
    private void measureStems() {
        final int token = ++measureToken;
        final Stems.Set set = stemSet;
        clearMeasured();
        measuredNow = null;
        setMeta("Measuring");
        Thread t = new Thread(() -> {
            try {
                Audio a = Stems.mix(set, null, null);
                int count = 0;
                for (int i = 0; i < Stems.COUNT; i++) if (set.has(i)) count++;
                final String meta = trackMeta(a) + "  " + count + " stems";
                final Listen l = Listen.to(a);
                a = null;
                final Stems.Reading reading = Stems.read(set);
                main.post(() -> {
                    if (token != measureToken) return;
                    setMeta(meta);
                    measuredNow = l;
                    stemReading = reading;
                    applyAuto();
                    ui(x -> { x.showMeasured(l); x.drawStems(); });
                });
            } catch (Throwable e) {
                main.post(() -> { if (token == measureToken) setMeta("Could not measure these stems"); });
            }
        }, "measure");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private void showSettings() {
        android.graphics.Rect at = new android.graphics.Rect();
        sessionScreen.offsetDescendantRectToMyCoords(styleRow, at);
        sessionScreen.smoothScrollTo(0, at.top - Look.dp(10));
    }

    /** Back to the settings with the song loaded. These takes stay until the new ones finish. */
    private void remaster() {
        showCompare(false);
        statusNow = "Change your settings, then press Master It. These takes stay until the new ones are done.";
        statusLine.setText(statusNow);
        main.postDelayed(this::showSettings, 80);
    }

    private void drawLevels() {
        levelRow.removeAllViews();
        for (double l : LEVELS) {
            final double pick = l;
            levelRow.addView(parts.segment(String.format(Locale.US, "%.0f", l), l == level, Look.mono, v -> {
                level = pick; drawLevels(); meter.setTarget(pick); refreshCeiling();
            }));
        }
    }

    private void refreshCeiling() {
        ceilingLine.setText(String.format(Locale.US, "Target %.1f LUFS, true peak ceiling %.1f dBTP", level, Engineer.ceilingFor(level)));
    }

    private final float[] lightBars = new float[Spectrum.BARS];

    /** Lows, mids and highs for the lights behind the glass, from whatever is playing. */
    private boolean lightsNow(float[] three) {
        if (player.barsNow(lightBars)) {
            int third = lightBars.length / 3;
            for (int band = 0; band < 3; band++) {
                float most = 0;
                for (int i = band * third; i < Math.min(lightBars.length, (band + 1) * third); i++) most = Math.max(most, lightBars[i]);
                three[band] = most;
            }
            return true;
        }
        StemPlayer stems = stemPlayer;
        android.media.MediaPlayer mp = songPlayer;
        float[] levels = songLevels;
        if (stems == null && (mp == null || levels == null || levels.length == 0)) return false;
        int at = mp == null ? 0 : safePosition(mp) / 50;
        float now = stems != null ? stems.levelDb() : levels[Math.min(levels.length - 1, Math.max(0, at))];
        float before = stems != null ? stems.earlierDb() : levels[Math.min(levels.length - 1, Math.max(0, at - 4))];
        float level = Math.max(0, Math.min(1, (now + 26) / 18));
        // A file playing here gives one level, so its rises drive the top two lights.
        three[0] = level;
        three[1] = level * 0.8f;
        three[2] = Math.max(0, Math.min(1, (now - before) / 6 + 0.25f));
        return true;
    }

    /** The source plays here, with the Light Arc following its real level. */
    private void toggleSong() {
        if (songPlayer != null || stemPlayer != null) { stopSong(); return; }
        if (measuredNow == null) return;
        if (stemSet != null) { startStems(); return; }
        if (songUri == null && !savedSource()) return;
        player.pause();
        try {
            android.media.MediaPlayer mp = new android.media.MediaPlayer();
            mp.setAudioAttributes(new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build());
            if (songUri != null) mp.setDataSource(this, songUri);
            else mp.setDataSource(new File(sessionDir, "source.wav").getPath());
            mp.setOnCompletionListener(x -> stopSong());
            mp.setOnPreparedListener(x -> {
                if (songPlayer == x) x.start();
            });
            mp.setOnErrorListener((x, a, b) -> { stopSong(); return true; });
            songPlayer = mp;
            mp.prepareAsync();
            ui(MainActivity::followSong);
        } catch (IOException | RuntimeException e) {
            stopSong();
        }
    }

    private void followSong() {
        songPlay.setText("STOP SONG");
        final double[] blocks = measuredNow.loudness.blocks;
        final double blockMs = measuredNow.loudness.segmentFrames * 1000.0 / Math.max(1, songRate);
        meter.setLive(new MeterView.Live() {
            @Override public boolean on() { return songPlayer != null; }
            @Override public float light() {
                android.media.MediaPlayer mp = songPlayer;
                float[] levels = songLevels;
                if (mp == null || levels == null || levels.length == 0) return -24;
                return levels[Math.min(levels.length - 1, Math.max(0, safePosition(mp) / 50))];
            }
            @Override public float lufs() {
                android.media.MediaPlayer mp = songPlayer;
                if (mp == null || blocks.length == 0) return Float.NaN;
                return (float) blocks[Math.min(blocks.length - 1, (int) Math.max(0, safePosition(mp) / blockMs))];
            }
        });
    }

    private static int safePosition(android.media.MediaPlayer mp) {
        try { return mp.getCurrentPosition(); } catch (IllegalStateException e) { return 0; }
    }

    private static void stopSong() {
        android.media.MediaPlayer mp = songPlayer;
        songPlayer = null;
        if (mp != null) {
            try { mp.release(); } catch (RuntimeException ignored) { }
        }
        StemPlayer stems = stemPlayer;
        stemPlayer = null;
        if (stems != null) { stemFrom = stems.fraction(); stems.stop(); }
        ui(a -> {
            a.songPlay.setText("PLAY SONG");
            a.meter.setLive(null);
        });
    }

    private void showMeasured(Listen l) {
        meter.setMeasured(l.loudness.integrated);
        songPlay.setVisibility(hasSource() ? View.VISIBLE : View.GONE);
        if (songPlayer != null) followSong();
        if (stemPlayer != null) followStems();
        measuredLufs.setText(String.format(Locale.US, "%.1f", l.loudness.integrated));
        measuredPeak.setText(String.format(Locale.US, "%.1f", l.truePeakDb));
        measuredRange.setText(String.format(Locale.US, "%.1f", l.loudness.lra));
    }

    private void clearMeasured() {
        stopSong();
        meter.setMeasured(Double.NaN);
        songPlay.setVisibility(View.GONE);
        measuredLufs.setText("--"); measuredPeak.setText("--"); measuredRange.setText("--");
    }

    /** Reads the real numbers in the background; Master it never waits for this. */
    private void measureSource(Uri uri) {
        final int token = ++measureToken;
        clearMeasured();
        measuredNow = null;
        Thread t = new Thread(() -> {
            try {
                final SourceInfo info = new SourceInfo();
                Audio a = Decoder.open(app, uri, info);
                final String meta = trackMeta(a) + "  " + info.words();
                final String tooLong = Limits.warning(a.frames(), a.rate);
                final long frames = a.frames();
                Listen l = Listen.to(a);
                final float[] levels = Spectrum.fastLevels(a, l.loudness.integrated);
                final int rate = a.rate;
                main.post(() -> {
                    if (token != measureToken) return;
                    setMeta(meta);
                    sourceNow = info;
                    if (tooLong != null) {
                        statusNow = tooLong;
                        ui(x -> { x.statusLine.setText(statusNow); Toast.makeText(x, tooLong, Toast.LENGTH_LONG).show(); });
                    } else if (info.lossy) {
                        statusNow = info.notes().get(0);
                        ui(x -> { x.statusLine.setText(statusNow); Toast.makeText(x, "Lossy " + info.codec + " source: a WAV of this song would master better. Mastering it still works.", Toast.LENGTH_LONG).show(); });
                    }
                    measuredNow = l;
                    songFrames = frames;
                    songLevels = levels;
                    songRate = rate;
                    ui(x -> x.showMeasured(l));
                });
            } catch (Throwable e) {
                main.post(() -> { if (token == measureToken) setMeta("Could not measure this file"); });
            }
        }, "measure");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private static String trackMeta(Audio a) {
        return String.format(Locale.US, "%s  %.1f kHz", clock(a.seconds()), a.rate / 1000.0);
    }

    /** Each LED shows only what has really run: off, done, or running now. */
    /** The stage at work flashes in its own colour. A finished stage stays lit. */
    private void lightPath(int running) {
        for (int i = 0; i < leds.length; i++) {
            int colour = STAGE_COLOURS[i];
            boolean lit = i == running ? flashOn : stageDone[i];
            leds[i].setBackground(Look.shape(lit ? colour : colour & 0x00FFFFFF | 0x38000000, 0, 5));
            modules[i].setBackground(Look.shape(lit ? colour & 0x00FFFFFF | 0x33000000 : Look.WELL, lit ? colour : Look.HAIR, 7));
        }
    }

    private static void setMeta(String text) {
        metaNow = text;
        ui(a -> a.songMeta.setText(text));
    }

    private void resetPath(boolean done) {
        java.util.Arrays.fill(stageDone, done);
        runningStage = -1;
        lightPath(-1);
    }

    private static int stageOf(String step) {
        if (step.contains("EQ") || step.contains("Cleaning") || step.contains("verses")) return 0;
        if (step.contains("harsh")) return 1;
        if (step.contains("riding") || step.contains("bus compressor")) return 2;
        if (step.contains("colour")) return 3;
        if (step.contains("level") || step.contains("low end") || step.contains("easing") || step.contains("density")) return 4;
        if (step.contains("clipper") || step.contains("checking")) return 5;
        return 0;
    }

    // Compare screen ----------------------------------------------------------

    private ScrollView buildCompare() {
        ScrollView s = screen();
        LinearLayout header = parts.row();
        ImageButton back = new ImageButton(this);
        back.setImageResource(R.drawable.ic_back);
        back.setBackground(null);
        back.setContentDescription("Back");
        back.setOnClickListener(v -> showCompare(false));
        header.addView(back, new LinearLayout.LayoutParams(Look.dp(48), Look.dp(48)));
        LinearLayout compareBrand = new LinearLayout(this);
        compareBrand.setOrientation(LinearLayout.VERTICAL);
        TextView title = parts.text("COMPARE", Look.title, 24, Look.TEXT);
        title.setLetterSpacing(0.14f);
        compareBrand.addView(title);
        compareBrand.addView(parts.text("A/B MASTERING MONITOR", Look.label, 10, Look.AMBER_DIM));
        header.addView(compareBrand);
        header.addView(parts.grow());
        compareBadge = parts.text("LEVEL MATCHED", Look.label, 12, Look.AMBER);
        compareBadge.setGravity(Gravity.CENTER);
        compareBadge.setPadding(Look.dp(9), Look.dp(8), Look.dp(9), Look.dp(8));
        compareBadge.setBackground(Look.shape(Look.WELL, Look.AMBER, 6));
        header.addView(compareBadge);
        column.addView(header, Parts.line(Look.dp(58), 0));

        LinearLayout display = parts.panel(8, column);
        display.addView(parts.label("LISTENING ROOM"));
        LinearLayout tabs = parts.row();
        waveTab = parts.segment("LIGHTS", true, Look.label, v -> showTone(false));
        toneTab = parts.segment("TONE", false, Look.label, v -> showTone(true));
        tabs.addView(waveTab);
        tabs.addView(toneTab);
        display.addView(tabs, Parts.line(Look.dp(50), 9));
        LinearLayout well = new LinearLayout(this);
        well.setOrientation(LinearLayout.VERTICAL);
        well.setPadding(Look.dp(8), Look.dp(8), Look.dp(8), Look.dp(6));
        well.setBackground(Look.shape(Look.WELL, Look.HAIR, 6));
        FrameLayout top = new FrameLayout(this);
        neon = new NeonView(this);
        neon.setSource(player::barsNow);
        top.addView(neon, new FrameLayout.LayoutParams(Parts.MATCH, Look.dp(190)));
        tone = new ToneView(this);
        tone.setVisibility(View.GONE);
        top.addView(tone, new FrameLayout.LayoutParams(Parts.MATCH, Look.dp(190)));
        well.addView(top, Parts.line(Parts.WRAP, 0));
        wave = new WaveView(this);
        wave.setSeek(player::seek);
        well.addView(wave, Parts.line(Look.dp(64), 6));
        display.addView(well, Parts.line(Parts.WRAP, 8));

        LinearLayout now = parts.row();
        LinearLayout nowText = new LinearLayout(this);
        nowText.setOrientation(LinearLayout.VERTICAL);
        nowText.addView(parts.label("SELECTED"));
        selectedName = parts.text("", Look.title, 24, Look.AMBER);
        nowText.addView(selectedName);
        now.addView(nowText, new LinearLayout.LayoutParams(0, Parts.WRAP, 1));
        timeNow = parts.text("0:00 / 0:00", Look.mono, 15, Look.MID);
        now.addView(timeNow);
        display.addView(now, Parts.line(Parts.WRAP, 8));

        LinearLayout controls = parts.row();
        Button back10 = parts.button("-10 s", v -> nudge(-10));
        Look.type(back10, Look.mono, 14, Look.TEXT);
        controls.addView(back10, Parts.share(Look.dp(56), 1, 0));
        playButton = new ImageButton(this);
        playButton.setImageResource(R.drawable.ic_play);
        Look.surface(playButton, Look.gold(36));
        playButton.setContentDescription("Play");
        playButton.setOnClickListener(v -> togglePlay());
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(Look.dp(72), Look.dp(72));
        pp.leftMargin = Look.dp(14);
        pp.rightMargin = Look.dp(14);
        controls.addView(playButton, pp);
        Button ahead10 = parts.button("+10 s", v -> nudge(10));
        Look.type(ahead10, Look.mono, 14, Look.TEXT);
        controls.addView(ahead10, Parts.share(Look.dp(56), 1, 0));
        display.addView(controls, Parts.line(Parts.WRAP, 10));

        LinearLayout match = parts.panel(10, column);
        LinearLayout matchTop = parts.row();
        matchTop.addView(parts.label("LEVEL MATCH"));
        matchTop.addView(parts.grow());
        matchState = parts.text("", Look.label, 15, Look.BG);
        matchState.setLetterSpacing(0.1f);
        matchState.setPadding(Look.dp(12), Look.dp(3), Look.dp(12), Look.dp(3));
        matchTop.addView(matchState);
        match.addView(matchTop);
        matchLine = parts.text("", Look.body, 13, Look.MID);
        match.addView(matchLine, Parts.line(Parts.WRAP, 6));
        matchButton = parts.button("", v -> toggleMatch());
        match.addView(matchButton, Parts.line(Look.dp(48), 8));
        match.addView(parts.label("LISTEN ON"), Parts.line(Parts.WRAP, 12));
        previewRow = new LinearLayout(this);
        previewRow.setOrientation(LinearLayout.VERTICAL);
        match.addView(previewRow, Parts.line(Parts.WRAP, 6));
        previewNote = parts.text("Rough preview of a typical device, not a measurement. Your files are not changed.", Look.body, 12, Look.DIM);
        previewNote.setVisibility(View.GONE);
        match.addView(previewNote, Parts.line(Parts.WRAP, 6));
        outputLine = parts.text("", Look.body, 12, Look.DIM);
        outputLine.setVisibility(View.GONE);
        match.addView(outputLine, Parts.line(Parts.WRAP, 6));

        LinearLayout columns = parts.row();
        columns.setPadding(Look.dp(12), 0, Look.dp(12), 0);
        columns.addView(parts.label("MASTER VERSIONS"), new LinearLayout.LayoutParams(0, Parts.WRAP, 1));
        addColumn(columns, parts.label("LUFS"), 60);
        addColumn(columns, parts.label("dBTP"), 54);
        addColumn(columns, parts.label("LRA LU"), 58);
        column.addView(columns, Parts.line(Parts.WRAP, 14));
        versionList = new LinearLayout(this);
        versionList.setOrientation(LinearLayout.VERTICAL);
        column.addView(versionList, Parts.line(Parts.WRAP, 4));

        importButton = parts.button("Import Stem Lab master", v -> pick(PICK_MASTER));
        Look.type(importButton, Look.body, 15, Look.TEXT);
        GradientDrawable dash = Look.shape(Look.BG, 0, 8);
        dash.setStroke(Look.dp(1), Look.AMBER_DIM, Look.dp(5), Look.dp(4));
        Look.surface(importButton, dash);
        column.addView(importButton, Parts.line(Look.dp(52), 6));
        Button again = parts.button("REMASTER", v -> remaster());
        Look.surface(again, Look.shape(Look.BG, Look.AMBER, 7));
        Look.type(again, Look.title, 18, Look.AMBER);
        again.setLetterSpacing(0.1f);
        column.addView(again, Parts.line(Look.dp(52), 6));

        gapPanel = parts.panel(10, column);
        gapPanel.addView(parts.label("AGAINST YOUR RECORDS"));
        gapLine = parts.text("", Look.mono, 13, Look.TEXT);
        gapPanel.addView(gapLine, Parts.line(Parts.WRAP, 6));

        checkPanel = parts.panel(10, column);
        checkPanel.addView(parts.label("DISTORTION CHECK"));
        checkLine = parts.text("", Look.body, 14, Look.TEXT);
        checkPanel.addView(checkLine, Parts.line(Parts.WRAP, 6));
        spotRows = new LinearLayout(this);
        spotRows.setOrientation(LinearLayout.VERTICAL);
        checkPanel.addView(spotRows, Parts.line(Parts.WRAP, 4));
        streamLine = parts.text("", Look.body, 13, Look.DIM);
        checkPanel.addView(streamLine, Parts.line(Parts.WRAP, 8));

        // Kept apart from the level-matched comparison above: this only estimates, it plays nothing.
        spotifyPanel = parts.panel(10, column);
        spotifyPanel.addView(parts.label("SPOTIFY ESTIMATE"));
        spotifyLine = parts.text("", Look.mono, 13, Look.TEXT);
        spotifyPanel.addView(spotifyLine, Parts.line(Parts.WRAP, 6));
        TextView spotifyNote = parts.text(Reports.spotifyNote(), Look.body, 12, Look.DIM);
        spotifyPanel.addView(spotifyNote, Parts.line(Parts.WRAP, 6));

        LinearLayout blindPanel = parts.panel(10, column);
        LinearLayout blindTop = parts.row();
        blindTop.addView(parts.label("BLIND TEST"));
        blindTop.addView(parts.grow());
        blindState = parts.text("", Look.label, 15, Look.TEXT);
        blindState.setLetterSpacing(0.1f);
        blindState.setPadding(Look.dp(12), Look.dp(3), Look.dp(12), Look.dp(3));
        blindTop.addView(blindState);
        blindPanel.addView(blindTop);
        blindLine = parts.text("", Look.body, 13, Look.MID);
        blindPanel.addView(blindLine, Parts.line(Parts.WRAP, 6));
        blindButton = parts.button("", v -> blindStep());
        blindPanel.addView(blindButton, Parts.line(Look.dp(48), 8));
        tasteLine = parts.text("", Look.body, 12, Look.DIM);
        blindPanel.addView(tasteLine, Parts.line(Parts.WRAP, 8));

        LinearLayout releaseCard = parts.row();
        releaseCard.setPadding(Look.dp(14), 0, Look.dp(8), 0);
        releaseCard.setMinimumHeight(Look.dp(52));
        Look.surface(releaseCard, Look.metal(8));
        releaseCard.setClickable(true);
        releaseCard.setContentDescription("Release details");
        releaseCard.setOnClickListener(v -> toggleRelease());
        releaseCard.addView(parts.text("Release details", Look.strong, 16, Look.TEXT), new LinearLayout.LayoutParams(0, Parts.WRAP, 1));
        releaseChevron = new ImageView(this);
        releaseChevron.setImageResource(R.drawable.ic_chevron);
        releaseCard.addView(releaseChevron, new LinearLayout.LayoutParams(Look.dp(36), Look.dp(36)));
        column.addView(releaseCard, Parts.line(Parts.WRAP, 10));
        releasePanel = new LinearLayout(this);
        releasePanel.setOrientation(LinearLayout.VERTICAL);
        releasePanel.setPadding(Look.dp(12), Look.dp(4), Look.dp(12), Look.dp(12));
        releasePanel.setBackground(Look.metal(8));
        releasePanel.setVisibility(View.GONE);
        SharedPreferences prefs = getSharedPreferences("release", MODE_PRIVATE);
        titleField = parts.field(releasePanel, "TITLE", "", 8);
        titleField.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence t, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence t, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                if (fillingTitle) return;
                String t = e.toString().trim();
                titleNow = t.isEmpty() ? null : t;
            }
        });
        artistField = parts.field(releasePanel, "ARTIST", prefs.getString("artist", ""), 8);
        albumField = parts.field(releasePanel, "ALBUM", prefs.getString("album", ""), 8);
        yearField = parts.field(releasePanel, "YEAR", prefs.getString("year", ""), 8);
        trackField = parts.field(releasePanel, "TRACK NUMBER", "", 8);
        isrcField = parts.field(releasePanel, "ISRC", "", 8);
        releasePanel.addView(parts.label("FILES"), Parts.line(Parts.WRAP, 10));
        flacRow = parts.row();
        releasePanel.addView(flacRow, Parts.line(Look.dp(48), 6));
        flacNote = parts.text("", Look.body, 12, Look.DIM);
        releasePanel.addView(flacNote, Parts.line(Parts.WRAP, 6));
        drawExportFormat();
        column.addView(releasePanel, Parts.line(Parts.WRAP, 6));

        takeButton = parts.gold("PICK A TAKE", v -> saveSelected());
        column.addView(takeButton, Parts.line(Look.dp(60), 14));

        LinearLayout sheetCard = parts.row();
        sheetCard.setPadding(Look.dp(14), 0, Look.dp(8), 0);
        sheetCard.setMinimumHeight(Look.dp(52));
        Look.surface(sheetCard, Look.metal(8));
        sheetCard.setClickable(true);
        sheetCard.setContentDescription("Session Sheet");
        sheetCard.setOnClickListener(v -> toggleSheet());
        sheetCard.addView(parts.text("Session Sheet", Look.strong, 16, Look.TEXT), new LinearLayout.LayoutParams(0, Parts.WRAP, 1));
        sheetChevron = new ImageView(this);
        sheetChevron.setImageResource(R.drawable.ic_chevron);
        sheetCard.addView(sheetChevron, new LinearLayout.LayoutParams(Look.dp(36), Look.dp(36)));
        column.addView(sheetCard, Parts.line(Parts.WRAP, 10));
        sheetText = parts.text("", Look.body, 14, Look.MID);
        sheetText.setPadding(Look.dp(14), Look.dp(12), Look.dp(14), Look.dp(12));
        sheetText.setBackground(Look.shape(Look.PANEL, Look.HAIR, 8));
        sheetText.setVisibility(View.GONE);
        column.addView(sheetText, Parts.line(Parts.WRAP, 6));
        return s;
    }

    private void addColumn(LinearLayout row, TextView t, int widthDp) {
        t.setGravity(Gravity.END);
        row.addView(t, new LinearLayout.LayoutParams(Look.dp(widthDp), Parts.WRAP));
    }

    private void toggleSheet() {
        boolean open = sheetText.getVisibility() != View.VISIBLE;
        sheetText.setVisibility(open ? View.VISIBLE : View.GONE);
        sheetChevron.setRotation(open ? 180 : 0);
    }

    private void toggleRelease() {
        boolean open = releasePanel.getVisibility() != View.VISIBLE;
        releasePanel.setVisibility(open ? View.VISIBLE : View.GONE);
        releaseChevron.setRotation(open ? 180 : 0);
    }

    private void drawPreview() {
        previewRow.removeAllViews();
        Preview.Mode[] modes = Preview.Mode.values();
        LinearLayout r = null;
        for (int i = 0; i < modes.length; i++) {
            if (i % 3 == 0) { r = parts.row(); previewRow.addView(r, Parts.line(Look.dp(48), i == 0 ? 0 : 6)); }
            final Preview.Mode pick = modes[i];
            Button b = parts.segment(pick.label, pick == previewMode, Look.strong, v -> {
                previewMode = pick;
                applyPreview();
                drawPreview();
                refreshCompare();
            });
            Look.type(b, Look.strong, 14, pick == previewMode ? Look.BG : Look.TEXT);
            b.setPadding(0, 0, 0, 0);
            r.addView(b);
        }
        boolean speaker = onPhoneSpeaker();
        Preview.Mode worn = wornBuds();
        previewNote.setVisibility(previewMode == Preview.Mode.FULL ? View.GONE : View.VISIBLE);
        if (previewMode == Preview.Mode.PHONE && speaker) previewNote.setText("You are on the phone's speaker now, so this is the real thing. No preview added.");
        else if (previewMode.buds() && previewMode == worn) previewNote.setText("You are on your Galaxy " + worn.label + " now, so this is the real thing. No preview added.");
        else if (previewMode.buds() && worn != null) previewNote.setText("Adding only the difference between your " + worn.label + " and the " + previewMode.label + ". Your files are not changed.");
        else if (previewMode.buds() && speaker) previewNote.setText("Measured tuning of the Galaxy " + previewMode.label + ". Use headphones for this one: your phone's speaker changes the sound as well.");
        else if (previewMode.buds()) previewNote.setText("Measured tuning of the Galaxy " + previewMode.label + ", from published tests. Fit changes the bass. Your files are not changed.");
        else if (speaker && previewMode != Preview.Mode.MONO) previewNote.setText("Rough preview. Use headphones for this one: your phone's speaker changes the sound as well.");
        else previewNote.setText("Rough preview of a typical device, not a measurement. Your files are not changed.");
    }

    /** A preview of the thing you are already listening on would apply the same change twice. */
    private void applyPreview() {
        boolean real = previewMode == Preview.Mode.PHONE && onPhoneSpeaker();
        player.setPreview(real ? Preview.Mode.FULL : previewMode, wornBuds());
    }

    /** Galaxy Buds2 or Buds2 Pro when they are connected under their usual name, otherwise null. */
    private Preview.Mode wornBuds() {
        AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = d.getType();
            if (t != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && t != AudioDeviceInfo.TYPE_BLE_HEADSET) continue;
            Preview.Mode m = Preview.budsNamed(String.valueOf(d.getProductName()));
            if (m != null) return m;
        }
        return null;
    }

    private boolean onPhoneSpeaker() {
        AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            switch (d.getType()) {
                case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                case AudioDeviceInfo.TYPE_USB_HEADSET:
                case AudioDeviceInfo.TYPE_USB_DEVICE:
                case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                case AudioDeviceInfo.TYPE_BLE_HEADSET:
                case AudioDeviceInfo.TYPE_BLE_SPEAKER:
                    return false;
                default:
            }
        }
        return true;
    }

    private void showTone(boolean on) {
        neon.setVisibility(on ? View.GONE : View.VISIBLE);
        tone.setVisibility(on ? View.VISIBLE : View.GONE);
        Look.surface(waveTab, on ? Look.shape(Look.RAISED, Look.LINE, 5) : Look.gold(5));
        Look.surface(toneTab, on ? Look.gold(5) : Look.shape(Look.RAISED, Look.LINE, 5));
        waveTab.setTextColor(on ? Look.TEXT : Look.BG);
        toneTab.setTextColor(on ? Look.BG : Look.TEXT);
    }

    private void select(int shown) {
        selected = shown;
        player.select(order.get(shown));
        refreshCompare();
    }

    private void toggleMatch() {
        player.setMatched(!player.isMatched());
        refreshCompare();
    }

    /** Start, then reveal, then finish. Names and numbers stay hidden until the reveal. */
    private void blindStep() {
        if (order.isEmpty()) return;
        if (blind == BLIND_OFF) {
            matchBeforeBlind = player.isMatched();
            player.setMatched(true);
            blind = BLIND_ON;
            pickedShown = -1;
            Collections.shuffle(order);
            player.select(order.get(selected));
        } else if (blind == BLIND_ON) {
            pickedShown = selected;
            blind = BLIND_RESULTS;
            remember("blind", items.get(order.get(selected)).take);
        } else {
            int keep = order.get(selected);
            Collections.sort(order);
            selected = order.indexOf(keep);
            blind = BLIND_OFF;
            pickedShown = -1;
            player.setMatched(matchBeforeBlind);
        }
        refreshCompare();
    }

    private void drawVersions() {
        versionList.removeAllViews();
        boolean hide = blind == BLIND_ON;
        for (int i = 0; i < order.size(); i++) {
            final int shown = i;
            Item item = items.get(order.get(i));
            boolean on = i == selected;
            LinearLayout r = parts.row();
            r.setPadding(Look.dp(11), Look.dp(12), Look.dp(11), Look.dp(12));
            r.setMinimumHeight(Look.dp(74));
            GradientDrawable selection = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xFF3A2C1D, 0xFF211D1A});
            selection.setCornerRadius(Look.dp(10));
            selection.setStroke(Look.dp(1), Look.AMBER);
            Look.surface(r, on ? selection : Look.metal(10));
            View indicator = new View(this);
            indicator.setBackground(Look.shape(on ? Look.AMBER : Look.LINE, 0, 10));
            LinearLayout.LayoutParams dot = new LinearLayout.LayoutParams(Look.dp(11), Look.dp(11));
            dot.rightMargin = Look.dp(11);
            r.addView(indicator, dot);
            r.setClickable(true);
            r.setOnClickListener(v -> select(shown));
            LinearLayout names = new LinearLayout(this);
            names.setOrientation(LinearLayout.VERTICAL);
            String blindName = "Version " + (i + 1);
            TextView versionTitle = parts.text(hide ? blindName : item.name, Look.label, 20, on ? Look.AMBER : Look.TEXT);
            versionTitle.setSingleLine(true);
            versionTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            names.addView(versionTitle);
            if (!hide && blind != BLIND_RESULTS) {
                String detail = order.get(i) == 0 ? "ORIGINAL AUDIO"
                        : item.earlier ? "EARLIER ROUND"
                        : "Clean".equals(item.take) ? "TRANSPARENT / NEUTRAL"
                        : "Warm".equals(item.take) ? "ANALOGUE COLOUR"
                        : "Punch".equals(item.take) ? "TRANSIENT IMPACT"
                        : "Yours".equals(item.take) ? "BUILT FROM YOUR PICKS" : "IMPORTED MASTER";
                if (item.report != null) detail += item.report.passed() ? "  /  CLEAN" : "  /  CHECK";
                TextView versionDetail = parts.text(detail, Look.label, 10, item.report != null && !item.report.passed() ? Look.AMBER : Look.DIM);
                versionDetail.setSingleLine(true);
                versionDetail.setEllipsize(android.text.TextUtils.TruncateAt.END);
                names.addView(versionDetail);
            }
            if (blind == BLIND_RESULTS) {
                names.addView(parts.text(i == pickedShown ? blindName + ", your pick" : blindName, Look.body, 12, i == pickedShown ? Look.AMBER : Look.DIM));
            }
            r.addView(names, new LinearLayout.LayoutParams(0, Parts.WRAP, 1));
            addNumber(r, hide ? "" : number(item.lufs), 60, Look.TEXT);
            addNumber(r, hide ? "" : number(item.truePeak), 54, Look.MID);
            addNumber(r, hide ? "" : number(item.lra), 58, Look.MID);
            r.setContentDescription(hide ? blindName : item.name + ", " + number(item.lufs) + " LUFS, " + number(item.truePeak)
                    + " dBTP, " + number(item.lra) + " LU" + (on ? ", selected" : ""));
            versionList.addView(r, Parts.line(Parts.WRAP, i == 0 ? 0 : 8));
        }
    }

    /** Each take's automatic check, with a jump to any spot still worth a listen. */
    private void drawCheck(Item item, boolean hide) {
        checkPanel.setVisibility(hide || item == null ? View.GONE : View.VISIBLE);
        spotRows.removeAllViews();
        double total = length();
        Distortion.Report report = hide || item == null ? null : item.report;
        int count = report == null ? 0 : report.spots.size();
        double[] marks = new double[count];
        boolean[] serious = new boolean[count];
        for (int i = 0; i < count; i++) {
            marks[i] = total > 0 ? report.spots.get(i).startSeconds / total : 0;
            serious[i] = report.spots.get(i).audible;
        }
        wave.setMarks(marks, serious);
        drawGap(item, hide);
        // Blind: numbers would give the takes away, so the estimate waits too.
        spotifyPanel.setVisibility(hide || item == null ? View.GONE : View.VISIBLE);
        if (item != null && !hide) spotifyLine.setText(Spotify.summary(item.lufs, item.truePeak, Double.isNaN(item.peak) ? item.truePeak : item.peak));
        streamLine.setVisibility(item == null || item.streaming.isEmpty() ? View.GONE : View.VISIBLE);
        if (item == null) return;
        streamLine.setText(item.streaming);
        if (order.get(selected) == 0) {
            checkLine.setText(sourceFlatPeaks > 0 ? sourceFlatPeaks + " flat-topped peaks are already in this file. Mastering cannot undo them."
                    : "No flat-topped peaks found in the source.");
        } else if (report == null) {
            checkLine.setText("Only takes made here can be checked, because this needs the audio from before the limiter.");
        } else if (count == 0) {
            checkLine.setText(item.verdict + ". Nothing likely to be heard.");
        } else {
            checkLine.setText(item.verdict + ". Marked on the waveform. Tap a time to go there.");
        }
        LinearLayout r = null;
        int shown = Math.min(6, count);
        for (int i = 0; i < shown; i++) {
            if (i % 3 == 0) { r = parts.row(); spotRows.addView(r, Parts.line(Look.dp(48), i == 0 ? 2 : 6)); }
            final double at = report.spots.get(i).startSeconds;
            Button b = parts.button(clock(at), v -> {
                player.seek(at / Math.max(0.001, length()));
                wave.setFraction(player.fraction());
            });
            Look.type(b, Look.mono, 14, serious[i] ? Look.HOT : Look.AMBER);
            r.addView(b, Parts.share(Look.dp(48), 1, i % 3 == 0 ? 0 : 6));
        }
    }

    /** The take against the records it was aimed at, on more than tone. */
    private void drawGap(Item item, boolean hide) {
        boolean show = !hide && item != null && !Double.isNaN(refWidth) && order.get(selected) != 0;
        gapPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        StringBuilder b = new StringBuilder();
        if (!Double.isNaN(refPunch)) b.append(gap("Punch", item.punch, refPunch)).append('\n');
        b.append(gap("Low end", item.lowEnd(), refLow)).append('\n').append(gap("Width", item.width(), refWidth));
        Item closest = null;
        double best = Double.MAX_VALUE;
        for (Item i : items) {
            if (i.files == null || i.report == null) continue;
            double miss = Math.abs(i.lowEnd() - refLow) + Math.abs(i.width() - refWidth) + (Double.isNaN(refPunch) ? 0 : Math.abs(i.punch - refPunch));
            if (miss < best) { best = miss; closest = i; }
        }
        if (closest != null) b.append("\nClosest: ").append(closest.name);
        gapLine.setText(b.toString());
    }

    private static String gap(String name, double take, double records) {
        return String.format(Locale.US, "%-8s %+.1f dB vs records", name, take - records);
    }

    private static String number(double v) {
        return Double.isNaN(v) || Double.isInfinite(v) ? "--" : String.format(Locale.US, "%.1f", v);
    }

    private void addNumber(LinearLayout row, String value, int widthDp, int color) {
        TextView t = parts.text(value, Look.mono, 13, color);
        t.setGravity(Gravity.END);
        row.addView(t, new LinearLayout.LayoutParams(Look.dp(widthDp), Parts.WRAP));
    }

    /** Everything on this screen that follows the selection or the test state. */
    private void refreshCompare() {
        drawVersions();
        boolean hide = blind == BLIND_ON, any = !order.isEmpty();
        Item item = any ? items.get(order.get(selected)) : null;
        selectedName.setText(!any ? "Nothing yet" : hide ? "Version " + (selected + 1) : item.name);

        boolean matched = player.isMatched();
        matchState.setText(matched ? "ON" : "OFF");
        compareBadge.setText(matched ? "LEVEL MATCHED" : "UNMATCHED");
        compareBadge.setTextColor(matched ? Look.AMBER : Look.DIM);
        compareBadge.setBackground(Look.shape(Look.WELL, matched ? Look.AMBER : Look.LINE, 6));
        matchState.setTextColor(matched ? Look.BG : Look.TEXT);
        matchState.setBackground(matched ? Look.gold(4) : Look.shape(Look.WELL, Look.LINE, 4));
        matchButton.setText(matched ? "Turn level match off" : "Turn level match on");
        Look.enable(matchButton, !hide);
        if (hide) matchLine.setText("Held on during the blind test. Trims are hidden so they cannot give a version away.");
        else if (!any) matchLine.setText("Evens out playback level only. Your files are never changed.");
        else if (matched) {
            double trim = player.trimDb(order.get(selected));
            boolean real = Math.abs(trim) < 0.05, preview = previewMode != Preview.Mode.FULL;
            if (real && item.files != null) matchLine.setText(preview ? "Level is as saved, with a preview on. The saved file has no preview." : "Playing exactly as saved.");
            else matchLine.setText(String.format(Locale.US, "Playback trim on %s: %.1f dB. Your files are not changed.", item.name, real ? 0.0 : trim));
        }
        else matchLine.setText("Off: each version plays at its real level, so louder ones may seem better.");

        blindState.setText(blind == BLIND_OFF ? "OFF" : blind == BLIND_ON ? "ON" : "RESULTS");
        blindState.setTextColor(blind == BLIND_OFF ? Look.TEXT : Look.BG);
        blindState.setBackground(blind == BLIND_OFF ? Look.shape(Look.WELL, Look.LINE, 4) : Look.gold(4));
        if (blind == BLIND_OFF) {
            blindLine.setText("Shuffles the versions and hides their names and numbers.");
            blindButton.setText("Start blind test");
        } else if (blind == BLIND_ON) {
            blindLine.setText("Listen, select the one you prefer, then reveal.");
            blindButton.setText("Reveal results");
        } else {
            blindLine.setText(pickedShown >= 0 && pickedShown < order.size()
                    ? String.format(Locale.US, "Your pick, Version %d, was %s.", pickedShown + 1, items.get(order.get(pickedShown)).name) : "");
            blindButton.setText("End blind test");
        }
        tasteLine.setText(Taste.summary(tasteLog()));
        tasteLine.setVisibility(hide ? View.GONE : View.VISIBLE);
        Look.enable(blindButton, any && !importing);
        Look.enable(importButton, any && !hide && !working && !importing);
        Look.enable(playButton, any);

        wave.setBars(!any ? null : hide ? items.get(0).bars : item.bars);
        neon.setResting(Spectrum.resting(!any ? null : hide ? items.get(0).mid : item.mid));
        double[] source = targetMid == null || !any ? null : ToneView.againstTarget(items.get(0).mid, targetMid);
        double[] take = targetMid == null || !any || order.get(selected) == 0 || item.mid == null ? null : ToneView.againstTarget(item.mid, targetMid);
        tone.show(source, take, item == null ? "" : item.name, hide);
        drawCheck(item, hide);
        refreshTake(item);
    }

    private void refreshTake(Item item) {
        boolean hide = blind == BLIND_ON;
        boolean ready = item != null && item.files != null && !hide && !saving && !item.saved;
        if (saving && item != null) takeButton.setText("SAVING " + item.name.toUpperCase(Locale.US));
        else if (hide) takeButton.setText("BLIND TEST ON");
        else if (item == null || item.files == null) takeButton.setText("PICK A TAKE");
        else if (item.saved) takeButton.setText(item.name.toUpperCase(Locale.US) + " SAVED");
        else takeButton.setText("SAVE " + item.name.toUpperCase(Locale.US));
        takeButton.setEnabled(ready);
        takeButton.setAlpha(1f);
        if (ready) {
            Look.surface(takeButton, Look.gold(7));
            takeButton.setTextColor(Look.BG);
        } else if (item != null && item.saved && !hide) {
            takeButton.setBackground(Look.shape(Look.BG, Look.AMBER, 7));
            takeButton.setTextColor(Look.AMBER);
        } else {
            takeButton.setBackground(Look.shape(Look.PANEL, Look.LINE, 7));
            takeButton.setTextColor(Look.DIM);
        }
    }

    private static String clock(double seconds) {
        int s = (int) Math.max(0, seconds);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private double length() {
        return player.size() == 0 ? 0 : (double) player.get(0).header.frames / player.get(0).header.rate;
    }

    private void nudge(double seconds) {
        double total = length();
        if (total <= 0) return;
        player.seek(player.fraction() + seconds / total);
        wave.setFraction(player.fraction());
    }

    private void tick() {
        if (current != this) return;
        if (runningStage >= 0 && ++flashTick >= 2) {
            flashTick = 0;
            flashOn = !flashOn;
            lightPath(runningStage);
        }
        StemPlayer stems = stemPlayer;
        if (stems != null && stemSet != null && !stemSeeking) {
            double f = stems.fraction();
            stemSeek.setProgress((int) (f * 1000));
            stemTime.setText(clock(f * stemSet.seconds()) + " / " + clock(stemSet.seconds()));
        }
        if (compareScreen.getVisibility() == View.VISIBLE && player.size() > 0) {
            double f = player.fraction(), total = length();
            if (player.isPlaying()) wave.setFraction(f);
            wave.setLength(total);
            timeNow.setText(clock(f * total) + " / " + clock(total));
            boolean playing = player.isPlaying();
            playButton.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
            playButton.setContentDescription(playing ? "Pause" : "Play");
            // Follow headphones being connected or removed.
            if (++routeTick >= 10) {
                routeTick = 0;
                String usb = Usb.describe(this);
                String route = onPhoneSpeaker() + " " + wornBuds() + " " + usb;
                if (!route.equals(lastRoute)) {
                    lastRoute = route; applyPreview(); drawPreview();
                    outputLine.setVisibility(usb == null ? View.GONE : View.VISIBLE);
                    if (usb != null) outputLine.setText(usb);
                }
            }
        }
        main.postDelayed(this::tick, 100);
    }

    private void togglePlay() {
        if (player.isPlaying()) { player.pause(); return; }
        stopSong();
        player.play();
        neon.wake();
    }

    // Files -------------------------------------------------------------------

    private void pick(int code) {
        if (working) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/*");
        // Only the song is read again later (playing it, mastering it after a restart). References,
        // imported masters and stems are read once and copied, so they need no lasting access.
        if (code == PICK_SONG) i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if (code == PICK_STEMS) {
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "application/zip", "application/x-zip-compressed"});
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        startActivityForResult(i, code);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (result != RESULT_OK || data == null) return;
        if (code == PICK_STEMS) {
            List<Uri> uris = new ArrayList<>();
            android.content.ClipData many = data.getClipData();
            if (many != null) for (int i = 0; i < many.getItemCount(); i++) uris.add(many.getItemAt(i).getUri());
            else if (data.getData() != null) uris.add(data.getData());
            importStems(uris);
            return;
        }
        if (data.getData() == null) return;
        Uri uri = data.getData();
        if (code == PICK_SONG) {
            if (stemSet != null) clearStems();
            Access.keep(this, uri, data.getFlags());
            songUri = uri; song = nameOf(uri);
            Access.releaseAllBut(this, uri);
            songName.setText(song);
            titleNow = null;
            fillTitle();
            setMeta("Measuring");
            songAction.setText("Change");
            Look.enable(masterButton, true);
            resetPath(false);
            measureSource(uri);
        } else if (code == PICK_REFERENCE) {
            addReference(uri);
        } else if (code == PICK_MASTER) {
            importMaster(uri);
        }
    }

    private String nameOf(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) { String n = c.getString(i); int dot = n.lastIndexOf('.'); return dot > 0 ? n.substring(0, dot) : n; }
            }
        } catch (RuntimeException ignored) { }
        String last = uri.getLastPathSegment();
        if (last == null || last.isEmpty()) return "song";
        last = last.substring(last.lastIndexOf('/') + 1);
        int dot = last.lastIndexOf('.');
        return dot > 0 ? last.substring(0, dot) : last;
    }

    private static void status(String s) {
        statusNow = s;
        ui(a -> a.statusLine.setText(s));
    }

    private static void fail(Throwable e) { fail(e, true); }

    /** @param job whether a render or save had started the background service */
    private static void fail(Throwable e, boolean job) {
        String why = e instanceof OutOfMemoryError ? "The phone ran out of memory for this song. " + Limits.advice()
                : e.getMessage() == null || e.getMessage().isEmpty() ? "Something went wrong (" + e.getClass().getSimpleName() + ")" : e.getMessage();
        main.post(() -> {
            working = false;
            rendering = false;
            stopping = false;
            statusNow = why;
            java.util.Arrays.fill(stageDone, false);
            runningStage = -1;
            ui(a -> {
                a.applyBusy();
                a.lightPath(-1);
                a.statusLine.setText(why);
                Toast.makeText(a, why, Toast.LENGTH_LONG).show();
            });
            if (job) RenderService.end(app, why);
        });
    }

    private void applyBusy() {
        if (rendering) {
            // While a render runs this is the way out of a wrong setting.
            masterButton.setText(stopping ? "STOPPING" : "STOP MASTERING");
            masterButton.setEnabled(!stopping);
            masterButton.setAlpha(1f);
            masterButton.setBackground(Look.shape(Look.PANEL, stopping ? Look.LINE : Look.AMBER, 7));
            masterButton.setTextColor(stopping ? Look.DIM : Look.AMBER);
        } else if (working) {
            masterButton.setText("WORKING");
            masterButton.setEnabled(false);
            masterButton.setAlpha(1f);
            masterButton.setBackground(Look.shape(Look.PANEL, Look.LINE, 7));
            masterButton.setTextColor(Look.DIM);
        } else {
            masterButton.setText("MASTER IT");
            Look.surface(masterButton, Look.gold(7));
            masterButton.setTextColor(Look.BG);
            Look.enable(masterButton, hasSource());
        }
        progress.setVisibility(working ? View.VISIBLE : View.GONE);
        boolean takesReady = !order.isEmpty() && !rendering;
        backToTakes.setVisibility(takesReady ? View.VISIBLE : View.GONE);
        sessionScreen.setPadding(0, 0, 0, Look.dp(takesReady ? 172 : 116));
        if (working) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void busy(boolean on) {
        working = on;
        applyBusy();
    }

    private void stopRender() {
        stopping = true;
        Engineer.requestStop(true);
        applyBusy();
        status("Stopping");
    }

    /** Back to the session with the song still loaded, ready for the right settings. */
    private static void stopped() {
        working = false;
        rendering = false;
        stopping = false;
        Engineer.requestStop(false);
        java.util.Arrays.fill(stageDone, false);
        runningStage = -1;
        progressNow = 0;
        statusNow = items.isEmpty() ? "Stopped. Choose your settings and press Master It."
                : "Stopped. Your last takes are still here.";
        RenderService.end(app, null);
        ui(a -> {
            a.applyBusy(); a.lightPath(-1); a.statusLine.setText(statusNow);
            if (!order.isEmpty()) a.compareLink.setVisibility(View.VISIBLE);
        });
    }

    // Mastering ---------------------------------------------------------------

    private static final int NOTIFY_REQUEST = 9;

    /** Asks once, the first time a render starts. Refusing changes nothing but the notification. */
    private void askForNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33 || RenderService.notificationsAllowed(this)) return;
        SharedPreferences prefs = getSharedPreferences("choices", MODE_PRIVATE);
        if (prefs.getBoolean("askedNotifications", false)) return;
        prefs.edit().putBoolean("askedNotifications", true).apply();
        Toast.makeText(this, "Allow notifications to follow mastering from other apps. It works either way.", Toast.LENGTH_LONG).show();
        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, NOTIFY_REQUEST);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != NOTIFY_REQUEST) return;
        boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (!granted) Toast.makeText(this, "No notifications: progress and results show here in the app.", Toast.LENGTH_LONG).show();
    }

    /** Frames of the song as measured, for the length check at Master It. */
    private static long songFrames;

    private void master() {
        // Length against the memory this loudness needs: refuse what cannot fit, warn past the tested length.
        if (stemSet == null) {
            long frames = songFrames;
            int rate = songRate;
            if (frames <= 0 && savedSource()) {
                try { Wav.Header h = Wav.header(new File(sessionDir, "source.wav")); frames = h.frames; rate = h.rate; } catch (IOException ignored) { }
            }
            String said = Limits.forTarget(frames, rate, level);
            if (said != null) {
                Toast.makeText(this, said, Toast.LENGTH_LONG).show();
                status(said);
                if (said.startsWith("Too long")) return;
            }
        }
        stopSong();
        final double asked = level;
        final GenreBlend genres = selection();
        final boolean genresOverridden = !albumRecords().isEmpty() || !shelfRecords().isEmpty();
        final boolean commercialNow = commercial;
        final Target target = currentTarget();
        final Uri uri = songUri;
        final String songNow = song;
        final SourceInfo knownSource = sourceNow;
        final Stems.Set stems = stemSet;
        final double[] stemLevels = stemDb.clone();
        final boolean[] stemsMuted = stemMute.clone();
        final boolean stemsAuto = !stemManual;
        final float[] stemRides = stemRide;
        final Stems.Reading stemsRead = stemReading;
        final Target.Style stemStyle = style;
        final String name = song.replaceAll("[\\\\/:*?\"<>|]", "_");
        final String styleName = style.name();
        final List<String> log = tasteLog();
        final Engineer.Options options = new Engineer.Options();
        options.cleanUp = cleanUpOn;
        options.protectMastered = protectOn;
        options.forceProtect = forceProtectOn;
        options.keepSource = preserveOn;
        options.restoration = restorationNow;
        options.fromStems = stems != null;
        final boolean same = song.equals(masteredSong) && sessionDir != null && new File(sessionDir, "source.wav").exists();
        final String settings = settingsLabel();
        final List<Item> lastRound = new ArrayList<>();
        final String lastLabel = roundLabel;
        if (same) for (Item i : items) if (!i.earlier && i.report != null) lastRound.add(i);
        measureToken++;
        rendering = true;
        stopping = false;
        Engineer.requestStop(false);
        player.pause();
        blind = BLIND_OFF; pickedShown = -1;
        player.setMatched(true);
        previewMode = Preview.Mode.FULL;
        applyPreview();
        drawPreview();
        compareLink.setVisibility(View.GONE);
        busy(true);
        resetPath(false);
        progressNow = 0;
        progress.setProgress(0);
        RenderService.begin(app);
        awayTotal = 0;
        if (awayFrom != 0) awayFrom = System.nanoTime();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        final PowerManager.WakeLock lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "masterroom:render");
        lock.acquire(60 * 60 * 1000L);
        // Stopped or failed partway: the working copy goes at once, not at the next render.
        final Engineer.Session[] live = {null};
        worker.execute(() -> {
            try {
                long t0 = System.nanoTime();
                File base = app.getExternalFilesDir(null), home = new File(base, "session");
                File dir = new File(base, "session_new");
                deleteAll(dir);
                dir.mkdirs();
                status("Opening the song");
                final SourceInfo info = stems != null ? null : same && knownSource != null ? knownSource : new SourceInfo();
                Audio in = stems != null ? Stems.mix(stems, null, null)
                        : same ? Wav.read(new File(sessionDir, "source.wav")) : Decoder.open(app, uri, info);
                File sourceFile = new File(dir, "source.wav");
                Wav.write(sourceFile, in, 24);
                List<Engineer.Recipe> recipes = new ArrayList<>();
                for (Engineer.Take take : Engineer.Take.values()) if (!takesOff.contains(take.label)) recipes.add(take.recipe());
                Engineer.Recipe mine = takesOff.contains("Yours") ? null : Taste.yours(log, styleName);
                if (mine != null) recipes.add(mine);
                if (preserveOn) recipes.add(Engineer.preserve());
                if (recipes.isEmpty()) recipes.add(Engineer.Take.CLEAN.recipe()); // every take switched off: Clean, rather than nothing
                final int[] takeIndex = {-1};
                final int takeCount = recipes.size();
                final long[] lastNote = {0};
                Engineer.Progress bar = (step, p) -> {
                    int overall = takeIndex[0] < 0 ? p : 15 + (int) ((takeIndex[0] + Math.max(0, p - 20) / 80.0) * 85 / takeCount);
                    long now = System.currentTimeMillis();
                    if (now - lastNote[0] > 1000) { lastNote[0] = now; RenderService.update(app, step, overall); }
                    main.post(() -> {
                        statusNow = step;
                        progressNow = overall;
                        boolean showing = current != null;
                        markStageQuiet(step);
                        if (showing) { current.statusLine.setText(step); current.progress.setProgress(overall); current.lightPath(runningStage); }
                    });
                };
                final String meta = trackMeta(in) + (info != null && !info.codec.isEmpty() ? "  " + info.words() : "");
                float[] sourceBars = WaveView.measure(in, BARS);
                // Measured the same way as each master, for the before/after lines on the sheet.
                status("Measuring the source");
                final Analysis.Profile sourceProfile = Analysis.of(in);
                final int sourceRate = in.rate;
                // With stems the source stays the song as it came, and the balanced mix is mastered.
                Listen asItCame = null;
                if (stems != null) {
                    asItCame = Listen.to(in);
                    in = null;
                    double[] levels = stemLevels;
                    float[] rides = stemRides;
                    if (stemsAuto) {
                        Stems.Balance balance = Stems.decide(stemsRead != null ? stemsRead : Stems.read(stems), stemStyle);
                        levels = balance.levelDb;
                        rides = balance.rideDb;
                        options.stemNotes.add("Auto balance: " + balance.words());
                    }
                    in = Stems.render(stems, levels, rides, stemsMuted, options.cleanUp, dir, options.stemNotes, bar);
                }
                Audio[] holder = {in};
                in = null;
                Engineer.Session session = Engineer.prepare(holder, target, asked, options, bar);
                live[0] = session;
                final Listen before = asItCame != null ? asItCame : session.before;
                sourceFlatPeaks = session.sourceFlatPeaks;
                main.post(() -> { setMeta(meta); measuredNow = before; ui(a -> a.showMeasured(before)); });
                final List<Item> made = new ArrayList<>();
                Item sourceItem = new Item("Source", before, sourceBars, null);
                sourceItem.streaming = session.noise;
                made.add(sourceItem);
                List<Engineer.Result> results = new ArrayList<>();
                StringBuilder takeReports = new StringBuilder();
                for (Engineer.Recipe take : recipes) {
                    takeIndex[0]++;
                    Engineer.Result r = Engineer.master(session, take, asked, bar);
                    float[] bars = WaveView.measure(r.master, BARS);
                    Analysis.Profile masterProfile = Analysis.of(r.master);
                    status(take.label + ": writing the files");
                    File[] files = Engineer.deliver(r, dir, name + "_" + take.label);
                    r.master = null;
                    // The delivery check reads the 16-bit file back, as a player would get it.
                    status(take.label + ": checking the saved files");
                    Listen cd = Listen.to(Wav.read(files[1]));
                    takeReports.append(Reports.take(take.label, r.after, sourceRate, cd, asked, r.ceilingDb, r.streaming, sourceProfile, masterProfile));
                    results.add(r);
                    Item done = new Item(take.label, r.after, bars, files);
                    done.report = r.distortion;
                    done.verdict = r.verdict;
                    done.streaming = Streaming.describe(r.streaming, r.after.truePeakDb);
                    done.asked = asked; done.ceiling = r.ceilingDb; done.quick = r.streaming; done.protection = r.protection;
                    made.add(done);
                }
                session.release();
                final String text = Engineer.sheet(session, results) + albumCheck(results)
                        + (session.mastered == null ? "" : "\n\nALREADY-MASTERED CHECK\n" + session.mastered.describe()
                            + (session.protect ? "\n" + Mastered.plan() : protectOn ? "\nProtection is on but was not needed for this song" : "\nProtection is off (Settings: Mastered: protect)"))
                        + "\n\nGENRE\n" + genres.report(commercialNow, genresOverridden)
                        + Reports.source(info, before, sourceProfile, stems != null) + takeReports
                        + finishedLine(System.nanoTime() - t0);
                for (Item i : made) i.notes = text;
                // Only now do the old takes move aside, so stopping loses nothing.
                player.clear();
                File shelf = new File(base, "session_earlier");
                deleteAll(shelf);
                shelf.mkdirs();
                List<Item> kept = new ArrayList<>();
                for (Item i : lastRound) {
                    File[] moved = new File[i.files.length];
                    for (int f = 0; f < moved.length; f++) { moved[f] = new File(shelf, i.files[f].getName()); move(i.files[f], moved[f]); }
                    i.files = moved;
                    i.earlier = true;
                    i.name = i.take + ", " + lastLabel;
                    kept.add(i);
                }
                deleteAll(home);
                home.mkdirs();
                File[] fresh = dir.listFiles();
                if (fresh != null) for (File f : fresh) move(f, new File(home, f.getName()));
                dir.delete();
                for (Item i : made) if (i.files != null) for (int f = 0; f < i.files.length; f++) i.files[f] = new File(home, i.files[f].getName());
                List<Item> all = new ArrayList<>(made);
                all.addAll(kept);
                File playSource = new File(home, sourceFile.getName());
                // Every file is checked readable here, so "done" is only said once they really are.
                for (Item i : all) player.add(new AbPlayer.Version(i.name, i.files == null ? playSource : i.files[0], i.lufs, i.truePeak, i.report != null && !i.earlier));
                for (Item i : all) if (i.files != null && !(i.files[1].isFile() && i.files[1].length() > 44)) throw new IOException("The " + i.name + " file was not written in full");
                sessionDir = home;
                sheet = text;
                // On storage before "done" is said: a process killed the moment after still has this round.
                String notKept = null;
                try {
                    RoundStore.Round round = roundOf(all, songNow, uri, meta, settings, text, asked, session.sourceFlatPeaks,
                            new double[]{target.punchDb, target.widthDb, target.lowEndDb}, target.midDb);
                    round.source = info == null ? "" : info.store();
                    round.genres = genres.store();
                    RoundStore.save(roundFile(), round);
                } catch (IOException | RuntimeException e) {
                    notKept = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                }
                final String keptNote = notKept;
                main.post(() -> {
                    targetMid = target.midDb;
                    refPunch = target.punchDb; refWidth = target.widthDb; refLow = target.lowEndDb;
                    roundLabel = settings;
                    masteredSong = song;
                    if (info != null) sourceNow = info;
                    items.clear(); order.clear(); selected = 0;
                    working = false;
                    rendering = false;
                    stopping = false;
                    Engineer.requestStop(false);
                    items.addAll(all);
                    for (int i = 0; i < player.size(); i++) order.add(i);
                    selected = 0;
                    player.select(0);
                    java.util.Arrays.fill(stageDone, true);
                    runningStage = -1;
                    statusNow = keptNote == null ? "Done. Your takes are ready to compare."
                            : "Done, but the takes could not be kept for next time (" + keptNote + "). Save the ones you want before closing the app.";
                    if (keptNote != null) ui(a -> Toast.makeText(a, statusNow, Toast.LENGTH_LONG).show());
                    openCompareNext = true;
                    RenderService.end(app, "Your takes are ready to compare");
                    ui(a -> { a.finishRender(text); });
                });
            } catch (Engineer.Stopped e) {
                deleteAll(new File(app.getExternalFilesDir(null), "session_new"));
                main.post(MainActivity::stopped);
            } catch (Throwable e) {
                deleteAll(new File(app.getExternalFilesDir(null), "session_new"));
                // If it failed after the old takes were let go, put back whatever is still on storage,
                // so the list on screen always matches what the player holds.
                main.post(() -> { if (player.size() != items.size()) { items.clear(); order.clear(); loadRound(); ui(MainActivity::refreshCompare); } });
                fail(e);
            } finally {
                if (live[0] != null) live[0].release();
                if (lock.isHeld()) lock.release();
            }
        });
    }

    private void finishRender(String text) {
        applyBusy();
        lightPath(-1);
        statusLine.setText(statusNow);
        sheetText.setText(text);
        wave.setFraction(0);
        refreshCompare();
        compareLink.setVisibility(View.VISIBLE);
        compareScreen.scrollTo(0, 0);
        openCompareNext = false;
        showCompare(true);
    }

    private static void markStageQuiet(String step) {
        if (step.contains("riding")) for (int i = 2; i < stageDone.length; i++) stageDone[i] = false;
        int stage = stageOf(step);
        // Reaching a stage means everything before it is finished, even one this take skips.
        for (int i = 0; i <= stage; i++) stageDone[i] = true;
        runningStage = stage;
    }

    private void importMaster(Uri uri) {
        final String name = nameOf(uri);
        importing = true;
        importButton.setText("Measuring master");
        refreshCompare();
        worker.execute(() -> {
            try {
                Audio a = Decoder.open(app, uri);
                File f = new File(sessionDir, "imported_" + System.currentTimeMillis() + ".wav");
                Wav.write(f, a, 24);
                Listen l = Listen.to(a);
                float[] bars = WaveView.measure(a, BARS);
                final String shortName = name.length() > 16 ? name.substring(0, 16) : name;
                player.add(new AbPlayer.Version(shortName, f, l.loudness.integrated, l.truePeakDb, false));
                main.post(() -> {
                    items.add(new Item(shortName, l, bars, null));
                    order.add(player.size() - 1);
                    importing = false;
                    ui(x -> { x.importButton.setText("Import Stem Lab master"); x.refreshCompare(); });
                });
            } catch (Throwable e) {
                main.post(() -> {
                    importing = false;
                    ui(x -> { x.importButton.setText("Import Stem Lab master"); x.refreshCompare(); });
                });
                fail(e, false);
            }
        });
    }

    private Release.Info releaseInfo() {
        Release.Info i = new Release.Info();
        i.title = titleField.getText().toString().trim();
        // Never the placeholder: the song's name, else the last mastered song's, else a plain name.
        if (i.title.isEmpty() || i.title.equals("song")) {
            i.title = realSong() ? song : masteredSong != null && !masteredSong.isEmpty() && !masteredSong.equals("song") ? masteredSong : "Master Room master";
        }
        i.artist = artistField.getText().toString().trim();
        i.album = albumField.getText().toString().trim();
        i.year = yearField.getText().toString().trim();
        i.track = trackField.getText().toString().trim();
        i.isrc = isrcField.getText().toString().trim().replace("-", "");
        getSharedPreferences("release", MODE_PRIVATE).edit().putString("artist", i.artist).putString("album", i.album).putString("year", i.year).apply();
        return i;
    }

    private void saveSelected() {
        if (order.isEmpty()) return;
        final Item chosen = items.get(order.get(selected));
        if (chosen.files == null) return;
        final Release.Info info = releaseInfo();
        final ExportFormat selectedFormat = exportFormat; // Snapshot before worker begins.
        final String report = chosen.notes.isEmpty() ? sheet : chosen.notes;
        final String base = info.title.replaceAll("[\\\\/:*?\"<>|]", "_") + "_" + chosen.name;
        saving = true;
        refreshCompare();
        RenderService.begin(app);
        worker.execute(() -> {
            try {
                RenderService.update(app, "Saving " + chosen.name, -1);
                if (selectedFormat.flac)
                    RenderService.update(app, "Saving " + chosen.name + ": FLAC", -1);
                Exporter export = new Exporter(app.getContentResolver());
                ReleaseCheck.Context check = new ReleaseCheck.Context();
                check.asked = chosen.asked; check.ceiling = chosen.ceiling; check.verdict = chosen.verdict; check.quick = chosen.quick;
                check.provenance.add("Take saved: " + chosen.name + (chosen.earlier ? " (from an earlier round)" : ""));
                check.fullCodec = fullCodecOn;
                check.protection = chosen.protection == null ? "" : chosen.protection;
                RenderService.update(app, "Saving " + chosen.name + ": verifying the release", -1);
                final String verified = ExportPackage.publish(export, chosen.files[0], sessionDir, base,
                        info, report, selectedFormat, check);
                addToAlbum(chosen);
                // The files are out. Now the session notes the take as saved, on storage, before saying so.
                RoundStore.Round now = onMain(() -> { chosen.saved = true; return snapshotRound(); });
                String notKept = null;
                try {
                    RoundStore.save(roundFile(), now);
                } catch (IOException | RuntimeException e) {
                    notKept = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                }
                // v0.9.1: the verification result comes first, then the save.
                final String said = "Release check: " + verified + ". "
                        + (notKept == null ? "Saved " + selectedFormat.label + " to Download/Master Room with session report"
                        : "Saved " + selectedFormat.label + " to Download/Master Room. The session could not note it (" + notKept + ")");
                main.post(() -> {
                    saving = false;
                    remember("saved", chosen.take);
                    RenderService.end(app, "Saved to Download/Master Room");
                    ui(a -> {
                        a.refreshCompare();
                        a.refreshAlbum();
                        Toast.makeText(a, said, Toast.LENGTH_LONG).show();
                    });
                });
            } catch (Throwable e) {
                main.post(() -> { saving = false; ui(MainActivity::refreshCompare); });
                fail(e);
            }
        });
    }

    private static void copy(File f, OutputStream out) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[1 << 16];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
    }

    /** A rename that must happen: a copy is made when rename cannot, and failure is an error, not a lost file. */
    private static void move(File from, File to) throws IOException {
        if (from.renameTo(to)) return;
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] b = new byte[1 << 16];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        if (to.length() != from.length()) { to.delete(); throw new IOException("Could not move " + from.getName()); }
        from.delete();
    }

    private static void deleteAll(File dir) {
        File[] list = dir.listFiles();
        if (list != null) for (File f : list) f.delete();
    }

    // Finished masters stay on the phone until new ones replace them -----------

    private static String settingsLabel() {
        return (blend != null ? blend.label() : style.label) + (commercial ? " Comm " : " ") + String.format(Locale.US, "%.0f", level) + (stemSet != null ? " Stems" : "");
    }

    private static File roundFile() { return new File(app.getExternalFilesDir(null), "masters.properties"); }

    /** Runs on the main thread, where the session lives, and waits for the answer. */
    private static <T> T onMain(java.util.concurrent.Callable<T> job) throws Exception {
        java.util.concurrent.FutureTask<T> task = new java.util.concurrent.FutureTask<>(job);
        main.post(task);
        return task.get();
    }

    /** The round as it stands now. Main thread only. */
    private static RoundStore.Round snapshotRound() {
        return roundOf(items, song, songUri, metaNow, roundLabel, sheet, level, sourceFlatPeaks, new double[]{refPunch, refWidth, refLow}, targetMid);
    }

    private static RoundStore.Round roundOf(List<Item> list, String songName, Uri uri, String meta, String label, String sheetText,
                                            double lvl, int flat, double[] refs, double[] target) {
        RoundStore.Round r = new RoundStore.Round();
        r.song = songName; r.uri = uri == null ? "" : uri.toString(); r.meta = meta; r.label = label;
        r.sheet = sheetText; r.level = lvl; r.flat = flat;
        r.refs = refs;
        r.target = target;
        SourceInfo known = sourceNow;
        r.source = known == null ? "" : known.store();
        r.genres = selection().store();
        for (Item i : list) {
            if (i.files == null && !"Source".equals(i.take)) continue;
            RoundStore.Entry e = new RoundStore.Entry();
            e.name = i.name; e.take = i.take; e.lufs = i.lufs; e.lra = i.lra; e.truePeak = i.truePeak; e.punch = i.punch;
            e.mid = i.mid; e.side = i.side; e.bars = i.bars; e.files = i.files == null ? null : i.files.clone(); e.peak = i.peak;
            e.saved = i.saved; e.earlier = i.earlier; e.verdict = i.verdict; e.streaming = i.streaming; e.notes = i.notes; e.report = i.report;
            r.items.add(e);
        }
        return r;
    }

    /** After the app has been closed: puts the last masters back, files and results. Each take on its own. */
    private static void loadRound() {
        File home = new File(app.getExternalFilesDir(null), "session");
        File source = new File(home, "source.wav");
        RoundStore.Round r = RoundStore.load(roundFile(), source);
        if (r == null) return;
        List<Item> list = new ArrayList<>();
        player.clear();
        int skipped = r.skipped;
        for (RoundStore.Entry e : r.items) {
            Item i = new Item(e.name, e.take, e.lufs, e.lra, e.truePeak, e.punch, e.mid, e.side, e.bars, e.files);
            i.saved = e.saved; i.earlier = e.earlier; i.verdict = e.verdict; i.streaming = e.streaming; i.notes = e.notes; i.report = e.report;
            i.peak = e.peak;
            try {
                player.add(new AbPlayer.Version(i.name, i.files == null ? source : i.files[0], i.lufs, i.truePeak, i.report != null && !i.earlier));
                list.add(i);
            } catch (IOException | RuntimeException damaged) {
                skipped++;
            }
        }
        if (list.isEmpty()) { player.clear(); return; }
        items.clear(); items.addAll(list);
        order.clear();
        for (int n = 0; n < player.size(); n++) order.add(n);
        selected = 0;
        player.select(0);
        sessionDir = home;
        song = r.song;
        masteredSong = song;
        songUri = r.uri.isEmpty() ? null : Uri.parse(r.uri);
        // Without a kept grant the original cannot be read after a restart; the saved copy stands in.
        boolean gone = songUri != null && !Access.held(app, songUri);
        if (gone) songUri = null;
        Access.releaseAllBut(app, songUri);
        if (songUri != null) checkStillThere(songUri, source.isFile());
        metaNow = r.meta;
        titleNow = null;
        sourceNow = SourceInfo.parse(r.source);
        roundLabel = r.label;
        sheet = r.sheet;
        level = r.level;
        sourceFlatPeaks = r.flat;
        refPunch = r.refs[0]; refWidth = r.refs[1]; refLow = r.refs[2];
        targetMid = r.target;
        statusNow = "Your masters from last time are still here."
                + (skipped > 0 ? " " + skipped + (skipped == 1 ? " take" : " takes") + " could not be brought back." : "")
                + (gone ? (source.isFile() ? " The original song file is no longer reachable; the saved copy is used instead." : " The original song file is no longer reachable.") : "");
        if (skipped > 0 || gone) restoreNote = statusNow;
        openCompareNext = true;
    }

    /** A kept grant can outlive the file (deleted, moved, card removed): check off the main thread. */
    private static void checkStillThere(final Uri uri, final boolean copy) {
        Thread t = new Thread(() -> {
            if (Access.readable(app, uri)) return;
            main.post(() -> {
                if (!uri.equals(songUri)) return;
                songUri = null;
                Access.releaseAllBut(app, null);
                statusNow = "Your masters from last time are still here. The original song file is no longer reachable"
                        + (copy ? "; the saved copy is used instead." : ".");
                ui(a -> {
                    a.statusLine.setText(statusNow); a.applyBusy();
                    Toast.makeText(a, statusNow, Toast.LENGTH_LONG).show();
                });
            });
        }, "check-song");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /** Stands in for Android closing the app, for the screen test. */
    public void forgetAndReload() {
        player.clear(); items.clear(); order.clear();
        songUri = null; song = null; masteredSong = null;
        loadRound();
        restore();
    }

    // Reference shelf: only the measured numbers are stored ---------------------

    private File shelf() { return new File(app.getFilesDir(), "references_" + style.name() + ".txt"); }

    private List<Listen> shelfRecords() {
        List<Listen> out = new ArrayList<>();
        File f = shelf();
        if (!f.exists()) return out;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\\|");
                if (p.length >= 3) out.add(Listen.fromBands(numbers(p[1]), numbers(p[2]), p.length > 3 ? Double.parseDouble(p[3]) : Double.NaN));
            }
        } catch (IOException | NumberFormatException ignored) { }
        return out;
    }

    private static double[] numbers(String csv) {
        String[] p = csv.split(",");
        double[] d = new double[p.length];
        for (int i = 0; i < p.length; i++) d[i] = Double.parseDouble(p[i]);
        return d;
    }

    private static String csv(double[] d) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < d.length; i++) b.append(i == 0 ? "" : ",").append(String.format(Locale.US, "%.2f", d[i]));
        return b.toString();
    }

    private Target currentTarget() {
        List<Listen> album = albumRecords();
        if (!album.isEmpty()) return Target.fromReferences("Album " + albumName() + ", " + album.size() + " finished song" + (album.size() == 1 ? "" : "s"), album, commercial);
        List<Listen> refs = shelfRecords();
        // One genre is exactly Target.builtIn, as before; a blend is one weighted curve for the same EQ.
        return refs.isEmpty() ? selection().target(commercial) : Target.fromReferences(refs.size() + " reference records", refs, commercial);
    }

    private void refreshReferences() {
        int n = shelfRecords().size();
        boolean album = !albumRecords().isEmpty();
        String records = n + " reference record" + (n == 1 ? "" : "s");
        referenceLine.setText(album ? (n == 0 ? "Album match is setting the tone, not the genre." : records + ", but album match sets the tone.")
                : n == 0 ? "Starting curve. Add 3 to 5 records you want to sound like."
                : records + " for " + style.label + ".");
        manageButton.setVisibility(n == 0 ? View.GONE : View.VISIBLE);
        if (n == 0) shelfList.setVisibility(View.GONE);
        drawShelf();
    }

    private List<String> shelfLines() {
        List<String> out = new ArrayList<>();
        File f = shelf();
        if (!f.exists()) return out;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) if (!line.trim().isEmpty()) out.add(line);
        } catch (IOException ignored) { }
        return out;
    }

    private void toggleShelf() {
        shelfList.setVisibility(shelfList.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
    }

    private void drawShelf() {
        shelfList.removeAllViews();
        List<String> lines = shelfLines();
        for (int i = 0; i < lines.size(); i++) {
            final int index = i;
            LinearLayout r = parts.row();
            TextView name = parts.text(lines.get(i).split("\\|")[0], Look.body, 14, Look.TEXT);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            r.addView(name, new LinearLayout.LayoutParams(0, Parts.WRAP, 1));
            Button remove = parts.link("REMOVE", v -> removeRecord(index));
            Look.type(remove, Look.label, 13, Look.AMBER);
            r.addView(remove, new LinearLayout.LayoutParams(Parts.WRAP, Look.dp(48)));
            shelfList.addView(r);
        }
    }

    private void removeRecord(int index) {
        List<String> lines = shelfLines();
        if (index >= lines.size()) return;
        lines.remove(index);
        try (PrintWriter w = new PrintWriter(new FileWriter(shelf()))) {
            for (String l : lines) w.println(l);
        } catch (IOException ignored) { }
        refreshReferences();
    }

    // Taste: which takes you choose ---------------------------------------------

    private static File tasteFile() { return new File(app.getFilesDir(), "taste.txt"); }

    private static List<String> tasteLog() {
        List<String> out = new ArrayList<>();
        File f = tasteFile();
        if (!f.exists()) return out;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) out.add(line);
        } catch (IOException ignored) { }
        return out;
    }

    private static void remember(String how, String take) {
        try (PrintWriter w = new PrintWriter(new FileWriter(tasteFile(), true))) {
            w.println(Taste.record(style.name(), how, take));
        } catch (IOException ignored) { }
    }

    // Album match: new songs aim at the album's finished tone -------------------

    private static File albumFile() { return new File(app.getFilesDir(), "album.txt"); }

    private static List<String> albumLines() {
        List<String> out = new ArrayList<>();
        File f = albumFile();
        if (!f.exists()) return out;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) if (!line.trim().isEmpty()) out.add(line);
        } catch (IOException ignored) { }
        return out;
    }

    private static String albumName() {
        List<String> lines = albumLines();
        return lines.isEmpty() ? "" : lines.get(0);
    }

    private List<Listen> albumRecords() {
        List<Listen> out = new ArrayList<>();
        List<String> lines = albumLines();
        for (int i = 1; i < lines.size(); i++) {
            String[] p = lines.get(i).split("\\|");
            try {
                if (p.length == 5) out.add(Listen.fromBands(numbers(p[3]), numbers(p[4])));
            } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    private void toggleAlbum() {
        if (albumFile().exists()) {
            albumFile().delete();
        } else {
            String name = albumField.getText().toString().trim();
            try (PrintWriter w = new PrintWriter(new FileWriter(albumFile()))) {
                w.println(name.isEmpty() ? "Current album" : name.replace("|", " "));
            } catch (IOException ignored) { }
        }
        refreshAlbum();
    }

    private void refreshAlbum() {
        List<String> lines = albumLines();
        boolean on = !lines.isEmpty();
        int songs = Math.max(0, lines.size() - 1);
        albumButton.setText(on ? "END ALBUM" : "START ALBUM");
        if (!on) albumLine.setText("Match a release in tone and loudness.");
        else if (songs == 0) albumLine.setText(lines.get(0) + ": save a take to set its sound.");
        else {
            String[] first = lines.get(1).split("\\|");
            albumLine.setText(String.format(Locale.US, "%s: %d song%s, target %s LUFS.", lines.get(0), songs, songs == 1 ? "" : "s", first[2]));
            try {
                double l = Double.parseDouble(first[2]);
                if (l != level) { level = l; drawLevels(); meter.setTarget(l); refreshCeiling(); }
            } catch (NumberFormatException ignored) { }
        }
        refreshReferences();
    }

    private static void addToAlbum(Item take) throws IOException {
        List<String> lines = albumLines();
        if (lines.isEmpty()) return;
        String key = song.replace("|", " ");
        String entry = key + "|" + String.format(Locale.US, "%.1f", take.lufs) + "|" + String.format(Locale.US, "%.0f", level) + "|" + csv(take.mid) + "|" + csv(take.side);
        boolean replaced = false;
        for (int i = 1; i < lines.size(); i++) {
            if (lines.get(i).startsWith(key + "|")) { lines.set(i, entry); replaced = true; }
        }
        if (!replaced) lines.add(entry);
        try (PrintWriter w = new PrintWriter(new FileWriter(albumFile()))) {
            for (String l : lines) w.println(l);
        }
    }

    /** How each take sits against the album so far, for the session sheet. */
    private String albumCheck(List<Engineer.Result> results) {
        List<String> lines = albumLines();
        if (lines.size() < 2) return "";
        double[] mid = new double[31];
        int n = lines.size() - 1;
        for (int i = 1; i < lines.size(); i++) {
            double[] m = numbers(lines.get(i).split("\\|")[3]);
            for (int k = 0; k < 31; k++) mid[k] += m[k] / n;
        }
        StringBuilder b = new StringBuilder(String.format(Locale.US, "%n%nAgainst %s:%n", lines.get(0)));
        for (Engineer.Result r : results) {
            double[] gap = ToneView.againstTarget(r.after.midDb, mid);
            b.append(String.format(Locale.US, "%s: lows %+.1f dB, top end %+.1f dB%n", r.take.label, band(gap, 40, 120), band(gap, 4000, 12000)));
        }
        return b.toString();
    }

    private static double band(double[] gap, double from, double to) {
        double sum = 0;
        int n = 0;
        for (int i = 0; i < 31; i++) if (Listen.BANDS[i] >= from && Listen.BANDS[i] <= to) { sum += gap[i]; n++; }
        return n == 0 ? 0 : sum / n;
    }

    private void addReference(Uri uri) {
        final String name = nameOf(uri).replace('|', ' ');
        final File file = shelf();
        statusLine.setText("Measuring " + name);
        statusNow = statusLine.getText().toString();
        busy(true);
        worker.execute(() -> {
            try {
                Audio a = Decoder.open(app, uri);
                Listen l = Listen.to(a);
                try (PrintWriter w = new PrintWriter(new FileWriter(file, true))) {
                    w.println(name + "|" + csv(l.midDb) + "|" + csv(l.sideDb) + "|" + String.format(Locale.US, "%.2f", l.punchDb));
                }
                main.post(() -> {
                    working = false;
                    statusNow = "Added " + name;
                    ui(x -> { x.applyBusy(); x.statusLine.setText(statusNow); x.refreshReferences(); });
                });
            } catch (Throwable e) {
                fail(e, false);
            }
        });
    }
}
