# Master Room (trial)

A separate experiment from Stem Lab. It shares no code with it. Stem Lab starts from the
mix and proves each change does no harm. Master Room starts from what a mastering studio does,
makes its decisions once, and leaves the final call to level-matched listening.

## The path

| Studio step | Here |
|---|---|
| Restoration first | `Repair`: isolated clicks, short dropouts, a stray burst before the song |
| Listen to the whole song first | `Listen`: BS.1770 loudness, true peak, mid and side tone in third octaves |
| Compare with reference records | `Target`: built-in starting curve, or measured from records you load (numbers only) |
| A few broad EQ moves, mid and side | `Eq`, `FirFilter`: four moves, 500 Hz-1 kHz left alone, linear phase |
| Centre the deep bass | Side low-cut below 100 Hz when the song needs it |
| Corrective dynamics | `DynamicBand`: harshness, sibilance, kick and bass peaks, each only when it jumps out |
| Ride the fader | `Rides`: only for songs that swing too far |
| Variable-mu bus compressor | `VariMu`: ratio rises with level, bass kept out of the detector |
| Transformer, tape, valve | `Tone`: at 4x, at a calibrated 0 VU = -18 dBFS |
| Check the print | `Eq.missing`: measures what the EQ really did and corrects it, then checks the low end after the chain |
| Clip, then limit | `Stack`: 4x soft clipper takes sudden peaks only, held notes go to a true-peak limiter |
| Noise | `Noise`: listens to the song's quiet moments for hiss, whine and hum that never change, and eases them only while the music is close to them |
| Clean-up | `CleanUp`: turns down narrow resonances only while they ring, and eases top-end specks that stand alone in time. Can be switched off |
| Sections | `Sections`: finds quieter and bigger parts of the song, corrects each slightly towards the whole, and lifts the centre if it loses ground in the big parts |
| Density | `Density`: on loud masters, eases each band's loudest moments so the limiter does less |
| Check before delivery | `Distortion`: compares audio before and after the loudness stage, judges what was added against what the music hides, then eases clipping or level until it is clean |
| Streaming check | `Streaming`: encodes the loudest 12 seconds to MP3 and AAC, decodes them and measures the true peak that comes back |
| Dither and deliver | `Wav`, `Flac`, `Release`: preserve the 24-bit native-rate master; publish FLAC, WAV or both as chosen. Internal 16-bit WAV and MP3 support remain for codec checks, not automatic delivery. |
| Decide by ear | `AbPlayer`: level-matched, gapless, optional blind test, imports a Stem Lab master |

Three takes: Clean, Warm, Punch. -14 LUFS uses a -1 dBTP ceiling; louder targets use -2 dBTP.

## Checks

`tools/check/.../EngineChecks.java` covers loudness, true peak, timing, the limiter ceiling,
resampling and awkward files. `tools/measure.py` re-measures masters with ffmpeg.
`tools/make_song.py` makes a synthetic test song, which is useful for measuring and useless for
judging sound.

Tuning still to be done by ear: the built-in tone curve, colour amounts, take settings, and how
much of the peak work the clipper should take (set on Brand New Boots: up to 2 dB of the ordinary
peak level, 2.5 dB on Punch).

## Stability checks (Android 0.8.2 and 0.8.3)

- `tools/check/WavChecks.java`: every valid WAV format (8/16/24/32-bit PCM, 32/64-bit float,
  plain and extensible, mono and stereo, 44.1 to 192 kHz) decodes exactly. Damaged files are
  refused with a reason and without a big allocation (run under `-Xmx64m`): cut short, false
  chunk sizes, huge declared sizes, bad or extended headers, unsupported formats, more than two
  channels, and data before the format chunk.
- `tools/check/.../WorkFileChecks.java`: every session has its own working copy, no session deletes
  another's, and stopping or failing leaves nothing behind.
- `tools/check/.../ui/SessionChecks.java`: old saved sessions load. One bad take never loses the
  others. Damaged or half-written files fall back to the last good copy.
- `tools/check/.../AudioIntegrity.java`: masters the same material with Clean, Warm and Punch at
  every target, and hashes every master and delivered file. CI runs it against main's engine in
  the same job, and any difference fails the build.
- `app/src/androidTest/.../ui/StabilityTest.java` runs on the emulator. It covers decoding WAV,
  MP3, AAC and Opus, AAC compared with the previous code, saves that fail partway, a player
  stress test, and a service stopped before it starts. `RestoreTest` runs after a force-stop
  (process death), and again with a damaged session.

Phone length limits. Memory was measured as the smallest heap that completes a master:
- 3:44 at 48 kHz fails at 215 MB and works at 250 MB.
- 7:28 at 48 kHz fails at 420 MB and works at 470 MB.

That is about 30 MB plus 1 MB per 48,900 frames at −14 LUFS. Louder targets need more, because the distortion check works harder. At −10, a 3:44 song fails at 280 MB, 5:50 works in 464 MB and 6:46 doesn't, which comes to about 1 MB per 36,000 frames. Louder targets therefore have their own limits, checked when you press Master It. From the phone's own large heap (`largeHeap` stays on):
- **Tested limit:** (heap − 48 MB for the screens − 30 MB) × 45,000 frames, an 8% margin. CI masters a song exactly this long, from one file and from stems, in 464 MB.
- **Hard limit:** (heap − 30 MB) × 48,900 frames. Longer files are refused when opened.
- **Between the two:** the song is tried with a warning. If memory runs out, the app says so and keeps the session.

On a 512 MB large heap (expected on the Galaxy S23 Ultra; the app reads the real figure at start):

| Sample rate | Tested at −14 | Hard at −14 | Tested louder (−12 to −10) | Hard louder |
|---|---|---|---|---|
| 44.1 kHz | 7:22 | 8:54 | 5:47 | 6:57 |
| 48 kHz | 6:46 | 8:11 | 5:19 | 6:24 |
| 96 kHz | 3:23 | 4:05 | 2:39 | 3:12 |
| 192 kHz | 1:41 | 2:02 | 1:19 | 1:36 |

For louder targets the tested limit is (heap − 48) MB × 33,000 frames and the hard limit is heap × 36,000 frames. CI also masters a 5:19 song at −10 in 464 MB. A song past a hard limit is refused when Master It is pressed, with the reason (at −10 it may say that −14 fits).

No minimum is promised. A phone with a smaller heap gets a shorter limit.

## Spotify and Suno additions (Android 0.8.3)

- **Targets:** −14 LUFS with a −1 dBTP ceiling by default, and −2 dBTP for louder masters. This logic was already in the engine and is unchanged.
- **Delivery check:** the session sheet reports the loudness and true peak measured from the saved files (the 16-bit 44.1 kHz WAV is read back). It says whether the target was met. When it wasn't, it says why, for example that the master stopped short rather than squash the song.
- **Spotify estimate:** Normal −14, Loud −11 and Quiet −19, from Spotify's published rules:
  - Normal and Quiet turn a song up only as far as −1 dBTP allows.
  - Loud uses a limiter at −1 dB sample peak.

  It is labelled as an estimate, it is separate from the level-matched A/B, and it is hidden during a blind test.
- **Encoding diagnostic:** the master's own true peak is shown apart from the peaks measured after local MP3 and AAC encoding. Lossy results are not required to stay under the ceiling. Ogg Vorbis isn't tested because Android has no Vorbis encoder.
- **FLAC (optional in v0.8.3, selectable in v0.8.4):**
  - A lossless copy of the 24-bit master at its own sample rate.
  - Encoded in Java and checked against the WAV sample for sample before it's saved.
  - `FlacChecks` runs our decoder, ffmpeg and `flac -t`.
- **Source format:** codec, rate, declared bits and the bits the samples really use. A 16-bit song in a 24-bit file is flagged. MP3 sources get a warning but can still be mastered. FLAC sources are read by the app's own decoder, sample for sample, on every phone (some Android versions hand FLAC over as already-decoded 16-bit PCM).
- **Measurements, before and after:**
  - Short-term loudness across the song, and loud against quiet passages (verse against chorus).
  - Presence and sibilance balance.
  - The top-end floor between hits (hiss raises it).

  Harshness, sibilance and pumping are not counted as defects, because no simple test tells them apart from the song's own drums.
- **USB DAC:** the app reports what Android says about bit-perfect output. Playback stays on Android's normal mixed output, and nothing claims to be bit-perfect.

## Android v0.8.4 — Lossless delivery selection

The **Release details → FILES** choice now has three options:

| Selection | Files saved to `Download/Master Room` |
|---|---|
| **FLAC** (new default) | `*_24bit.flac` + `*_session.txt` |
| **WAV** | `*_24bit.wav` + `*_session.txt` |
| **WAV + FLAC** | Both 24-bit lossless masters + `*_session.txt` |

- The saved WAV and FLAC retain the native master sample rate. FLAC is decoded and compared against the source 24-bit WAV, including checksum/integrity verification, before it becomes visible through MediaStore.
- Ordinary save operations **no longer publish 320 kbps MP3 or 16-bit/44.1 kHz WAV**. Their generation/decoding libraries and the 16-bit internal master used for listening diagnostics remain in the code unchanged; MP3 and AAC streaming checks continue to run.
- The app remembers the selected format. When upgrading from 0.8.3, **Also FLAC** maps to **WAV + FLAC** so an existing user's previous preference is respected; old users who did not enable it start with FLAC only. Subsequent selections are persisted independently.
- The same transactional MediaStore exporter publishes only the chosen files and the report; partial/failed saves are rolled back without removing earlier releases.
- All 24-bit WAV, FLAC, mastering engine, codec and DesktopCheck checks continue unchanged. CI also runs `ExportFormatChecks` and an Android `StabilityTest.losslessExportFormatsPublishExactlyTheChosenFiles` which checks each file manifest and FLAC integrity after reading back from MediaStore.
- A new v0.8.4 trial build is intentionally separate from the earlier v0.8.3 Spotify trial. PR #7 is still draft until approved.

## Android v0.8.6 — Intelligent genre blending

**One genre works as before.** Tapping a genre in the list replaces the genre and closes the list, exactly as in v0.8.5. The single-genre target is built from `Target.builtIn`, so every master is PCM-identical. CI masters all 48 genres, plus Commercial for the six research-backed ones, with v0.8.5's engine and this one, and diffs the PCM hashes.

**Blending.** Tap *Blend with another genre* to add a second genre, and a third if you want:
- The first genre is the primary. Tap a chip to make another genre primary, or × to remove it.
- Defaults are 70/30 and 60/25/15.
- Presets: Equal, Crossover (60/40 or 45/35/20), Primary (85/15 or 75/15/10) and Custom.
- Two genres use a balance slider. Three use ± 5% steps that keep the total at 100%.
- A genre at 0% has no effect.
- Removing down to one genre goes back to the plain single choice.

**How the target is built.** Every genre is a curve on the same 31 bands, from the same base shape. The blend is the weighted dB average of those curves, band by band. It is one curve, given to the existing EQ, so it gets the same four moves, strength and maximum correction as a single genre (strength and maximum correction are set only by Commercial). There are no extra stages. Weights change the tone only, never dynamics or loudness.

**Low roll-off.** This is part of each curve, not a protective filter. The 22 Hz subsonic filter, mono below 100 Hz and the low-end dynamics are separate and unchanged.

**Low-frequency check against the song.** Below 160 Hz, where the blend differs from the primary genre's curve:
- **More low end than the primary:** used only if the song really has low end at 40–63 Hz. It's used in full within 3 dB of what the primary expects, and not at all 9 dB or more short of it.
- **Less low end than the primary:** used only if the song has build-up. Nothing is taken out up to 2 dB above what the primary expects, and the full reduction applies at 8 dB above.

So a 15% Electronic influence won't add bass to an acoustic song that has none, and 30% Acoustic won't thin an electronic track's real sub-bass. This check uses the existing band measurements. It does not separate the kick from the bass guitar.

**Compatibility.** This is the RMS difference between curves, measured the way the EQ sees them, taken for the widest-apart pair in the blend. The thresholds come from all 1,128 pairs of the 48 genres:

| | Compatible (lower third) | Moderate (up to three quarters) | Significant (review blend) |
|---|---|---|---|
| Standard curves | ≤ 0.52 dB | ≤ 1.14 dB | above 1.14 dB |
| Commercial curves | ≤ 0.54 dB | ≤ 1.25 dB | above 1.25 dB |

Compatibility describes how far apart the targets are, not whether the music works. It never blocks a choice or changes weights.

**Commercial.** Each genre contributes its own curve: the larger research-backed one for Folk, Jazz, R&B / Soul, Funk / Disco, Hip-Hop and Electronic, and the standard one for the rest. The report names which is which, for example "Mixed-source Commercial blend".

**Reference records** still override the genres; the blend isn't mixed into them. The session sheet's GENRE section gives:
- the blend and primary genre;
- the target source and compatibility;
- the effective target as four offsets;
- the low-frequency decision;
- whether references override the blend.

**Saving.** Settings keep `style` (the primary, as before) plus `blend`. Sessions record `genres`. Older settings and sessions load as one genre at 100%.

**Primary genre only:** stem auto-balance, *Yours* learning and the reference shelf follow the primary genre, as before.

Checks: `GenreBlendChecks` (maths, thresholds, eight representative blends, low-frequency cases, full masters), `GenreIntegrity` (all genres against v0.8.5), `SessionChecks`, and `GenreBlendUiTest` on the emulator.

## Android v0.8.7 — Faster renders

Where a render's time went (profiled on a 3:30 song, 48 kHz, four takes): the 4x oversampler behind the
true-peak limiter, the clipper and the true-peak meter was about 61% of all the work, and it ran on two
threads however many cores the phone has.

- The oversampler now uses up to 8 cores. Upsampling phases, downsampling ranges and stretches of the
  true-peak scan are separate jobs; each output sample is still computed by the same loop, in the same
  order, so the master is bit-identical whatever the thread count (SpeedChecks: same hash at 2, 4 and 8
  threads, odd lengths, Stop still stops). Nothing about the sound changes.
- The short-term loudness line in the report uses plain characters (`_.:-=+*#`); the block characters
  showed as empty boxes on some phones.
- CI prints the render profile (RenderProfile) and the timings at each thread count; the emulator suite
  logs `PERF ... 2 threads vs N threads` and checks the two masters match.

Render time also depends on the phone: a long render that heats the phone slows down as it throttles, and
Android gives an app in the background fewer and slower cores, so keeping Master Room on screen while it
renders is noticeably faster.

## Android v0.8.8 — Render notes

- Renders already run under a foreground service with a wake lock, and keep the screen on while Master
  Room is open. The session sheet now also says how much of a render was spent with Master Room off screen
  ("Finished in 6.6 minutes, 2.0 of them with Master Room off screen"), because Android gives an app there
  fewer and slower cores (the same song took 31.2 minutes in 0.8.6 and 6.6 minutes kept on screen in 0.8.7).
- Report wording: the Sections line lists its EQ moves plainly (no brackets, "none" when there are none),
  and the genre compatibility line says "bass roll-off N Hz apart" instead of "low lean".
- Text only: the audio is bit-identical to 0.8.7.

## Android v0.9 — Professional output (development branch, not yet validated)

All new processing is optional. With it off, Clean, Warm and Punch are PCM-identical to v0.8.8 (CI masters the same material with both engines and diffs every hash).

- **Already-mastered protection** (`Mastered`, Settings → *Mastered: protect*, off by default). Every session measures whether the source is already mastered: at least −12 LUFS, sample peak within 1.5 dB of full scale and a peak-to-loudness ratio of 10 dB or less, or 20+ flat-topped peaks. With protection on and a mastered source: clean-up, harshness, sibilance and section moves are left out, the EQ runs at half strength, rides are off, compression is 30 % (at most 0.8 dB), colour 50 %, clipper 40 %, no density, and a song already louder than the target is only turned down. The session report always shows the finding.
- **Preserve take** (Settings → *Preserve take on*, off by default). An extra take: the shared repairs and EQ, then only the true-peak limiter; no rides, bus compression, colour, clipper or density; it stops short of the target rather than squash, and only turns down a louder song.
- **Full-track codec check** (`Streaming.checkFull`) for the take you save, beside the 12-second check that still runs on every take. Each check reports COMPLETE, INCOMPLETE, FAILED or NOT RUN, with every failure named; nothing incomplete counts as safe.
- **Export verification** (`ExportCheck`). The 24-bit WAV and the FLAC are reopened before publishing: PCM compared sample for sample with the master (the writer's own deterministic dither is replayed), integrated loudness, true peak, duration, sample rate, bit depth, RIFF sizes or FLAC CRCs and MD5, and a SHA-256 of each file. CI also measures the files with ffmpeg and `flac -t` (`tools/verify_export.py`).
- **Playback translation** (`Translation`, non-destructive): mono loudness change, correlation and time out of phase, low end lost in mono below 120 Hz, a 180 Hz–10 kHz small-speaker band, left/right balance.
- **Audio Forensics Inspector** (`Forensics`, engine only in this build): clipping, spectral cutoff, narrow resonances, noise floor, ultrasonic content, phase and DC, bits in use, and the tags the file declares. It states that it cannot show who or what made a recording and cannot confirm or rule out a watermark. It never edits audio or metadata.
- **Release verification report** (`ReleaseReport`), added to the saved session report: PASS, WARNING, FAIL or NOT TESTED per check, and a provenance record (source measurements, every processing step, the take's settings, file hashes). Listening is always NOT TESTED: release quality is decided by level-matched and blind comparison, not by the numbers.
- Delivery stays 24-bit WAV and FLAC at the master's own rate; MP3 and 16-bit remain internal codec tools only.

Checks: `V09Checks` (synthetic), `V09Export` + `tools/verify_export.py` (ffmpeg), and the v0.8.8 PCM comparison in CI. Real-music validation (already-mastered Suno files, dynamic recordings, several genres and formats) and listening are still to do before this branch is merged.

### v0.9.1 — review corrections and real-world findings (same branch)

- **Preserve, gain first.** With *Preserve take on*, the untouched source is kept for it. Its first candidate is one gain (plus a DC fix only if there is an offset): taken when it reaches the target under the ceiling with a 0.1 dB margin, or falls short by at most 1 LU (slightly quieter is preferred to limiting). Only otherwise does it use the true-peak limiter (about 1 dB average at most). No shared EQ, sections, noise reduction, de-essing or resonance control.
- **Already mastered: confidence.** Signs: a limiter ceiling (works at any loudness, so quieter masters with headroom are caught), peak-to-loudness, loudness range, flat tops; loudness only supports. Confidence 0–1 (likely ≥ 0.6, possible ≥ 0.4). Settings: *as usual / auto / always* (manual override). Protected takes are checked against **measured** gain reduction (compressor ≤ 0.8 dB average and ≤ 2 dB most, clipper ≤ 3 dB on ≤ 1 % of the song, limiter ≤ 1 dB average); if exceeded, one lighter second pass is rendered and both are reported.
- **Restoration strength** (Settings, tap to cycle): *as before* (v0.8.8, PCM-identical), *off*, *conservative*, *balanced*, *intensive*. The adaptive modes judge each steady tone: mains frequencies and their harmonics, and whines above 6 kHz, count as interference; a tone within 15 cents of a musical note below 2 kHz (e.g. 207.65 Hz, G♯3) and harmonic partials count as music. Uncertain findings are reported, not treated. Top-end clean-up is blended by strength and left untouched through high-frequency attacks (cymbals, picking, consonants). The combined tonal change of the shared stage is measured by octave and flagged for listening when large.
- **Delivered files verified.** The WAV and FLAC are read back from their pending Download entries, tags included, and checked (PCM sample for sample, strict RIFF container, FLAC CRC/MD5, rate, depth, duration, loudness, true peak, SHA-256 of the delivered bytes) before anything is published. A technical failure abandons the save. The verification result is shown before the save is reported.
- **Codec checks.** Safe only when COMPLETE; unavailable codecs, failed codecs and incomplete output are told apart; decoded MP3 and AAC durations are checked (0.25 s allowed for codec delay and padding); the full-track check is skipped with a reason when memory is short, and can be switched off (the 12-second check always runs).
- **Translation.** Silence is not assessed; a silent channel fails balance; the non-destructive check is tested on both channels before and after.
- **Forensics panel** (Settings → *Inspect source*): the inspector on the current song and its declared tags. It never infers authorship or watermarks.
- **Report.** Technical file integrity, automated measurements, diagnostics and listening are separate sections. Provenance now states: Master Room does not perform dedicated watermark manipulation. Watermark survival is not verified.

### v0.9.1 final review corrections

- CI runs `V091Checks` as its own required step (gain-only Preserve, mastered confidence and measured protection, codec status, tone judgement, acoustic controls, RIFF, 8-minute files).
- Export PCM equivalence is a separate report line: NOT TESTED when there is no reference master, never PASS.
- Codecs this device lacks get their own NOT TESTED line in every report and are never listed as verified; an incomplete codec check says "not verified".
- A protected take that still exceeds the measured limits after the lighter second pass is marked STILL EXCEEDED in the take report, its verdict and the release report (WARNING).
- Tone judgement uses behaviour, not frequency alone: whether the tone carries on when the music stops, its pitch spread where it dominates, and its steadiness in the gaps. Frequency (mains, musical note) only nudges. Controls: a bowed 207.65 Hz note with vibrato stays untouched even at Intensive; a steady 207 Hz electrical tone is still caught; 60 Hz hum and a 15.7 kHz whine are caught; a played 60 Hz bass note is not called hum.
- Acoustic controls: plucked strings and cymbal decays through Balanced restoration keep their top-end attacks and decay within 0.1 dB of the source.
- Take selection (Settings): Clean, Warm, Punch and Yours can each be left out, so only the wanted masters are rendered.
- `ListeningKit` (tools/check): for real recordings, renders Source, Preserve and Clean, level-matches them by gain only, names them A/B/C with a separate key, and writes `export-check.csv` for `tools/verify_export.py` (ffmpeg). The phone's comparison player is level-matched too. Real-recording validation and listening are still to be done.

### v0.9.2 Audio Forensics Inspector (branch `feature/v0.9.2-forensics-inspector`)

Diagnostic, read-only and non-destructive; not part of the mastering chain. Clean, Warm, Punch, Preserve, restoration, limiting, genre profiles, 4× oversampled true peak and native-rate 24-bit WAV/FLAC delivery are unchanged (CI still checks PCM identity with v0.8.8).

- **Seven expandable sections** (Signal integrity; Frequency and bandwidth; Resonance analysis; Noise analysis; Stereo and phase; Resolution and format; Metadata and provenance). Each finding has its measurement, a plain-English meaning, a level (Information, Caution, Confirmed defect) and a confidence. **Copy full report** and **Compare with takes** (Source vs Clean vs Preserve) are in the panel. Results are cached per file.
- **Resonances** are judged on independent indicators: harmonic relationships across peaks, a time-frequency comb test (is the peak one partial of a note where it sounds?), co-variation with related peaks, frequency movement (notes, vibrato), persistence across the song's quarters, presence in the quiet gaps, level following the music, Q and local prominence, and mains frequencies. Classes: likely musical harmonic, possible unwanted resonance, persistent narrowband anomaly, inconclusive. No EQ is applied from them.
- **Noise:** "Quiet-passage RMS level" replaces the old "noise floor" line. A background noise floor is estimated only for a steady broadband background (enough quiet moments, within 6 dB of each other, spectrally flat); otherwise "Insufficient evidence". Digital silence, hiss, hum and whine are reported separately (existing detectors).
- **Stereo:** correlation, mid/side energy, L/R balance, correlation and mono-sum change in five bands (20–120 Hz, 120–500 Hz, 500 Hz–2 kHz, 2–6 kHz, 6 kHz–Nyquist), low-frequency mono compatibility and width over time. Narrow or mono images are information, not defects.
- **Bandwidth:** clearly defined cutoff, gradual roll-off, insufficient high-frequency content, content to Nyquist, or uncertain, with confidence; no claim of lossy encoding, AI generation or upsampling.
- **Resolution:** declared container bit depth, observed quantisation grid (plus missing-code patterns), and an effective resolution only when a noise floor is measurable.
- **Ultrasonic:** share of energy and absolute RMS above 20 kHz, available band for the sample rate (bandwidth-limited at 44.1 kHz, unavailable below ~41 kHz), persistent versus transient. Information only.
- **Metadata:** declared tags (including Suno), independently measured facts, and C2PA presence (detected, not verified) kept apart.
- `ForensicsChecks` (CI gate): the reported 586/744/1324/1770/2355 Hz case (harmonics 4, 5, 9, 12, 16 of D3), steady interference, a fixed resonance, sine, white and pink noise, hum, hiss, mono, phase cancellation, clipping, 16/24-bit WAV, dither, 16-bit in a 24-bit container, upsampling, resampling, ultrasonic tone, FLAC tags, C2PA chunk, read-only guarantee and bounded time.

**v0.9.2 refinements (review of 11 Dec 2026):**
- **Bandwidth:** the *musical bandwidth* (a wall of 25 dB or more within about 1 kHz, down to 45 dB below the music) is reported separately from the *maximum detectable extent*. Faint energy above a wall (dither, noise, low ultrasonic content) no longer cancels the cutoff.
- **Declared bit depth** comes from the original file's own header (WAV `fmt ` including WAVE_FORMAT_EXTENSIBLE valid bits; FLAC STREAMINFO), with the declared sample rate. MP3 is reported as lossy with no fixed bit depth. The original is read once as its first 4 MB and last 2 MB, held in memory only.
- **Harmonics and resonances:** a peak on a harmonic that also sounds in the quietest moments with no harmonic note around it, or is far more persistent than the rest of its series, is flagged as a possible coinciding resonance and is not cleared as music. High confidence for a harmonic needs the time-frequency comb evidence and nothing against it, and is not given above 8 kHz. Resonances are never high confidence.
- **Clipping:** *full-scale clipping* (flat runs at 0 dBFS) is reported separately from *flattened peaks below full scale* (possible earlier clipping, or a clipper or limiter: caution at most, never a confirmed defect).
- **C2PA:** *No manifest detected*, *Inspection not supported* (the format, or container parts outside the inspected bytes), or *Manifest detected, not verified*.
- The limits statement appears once (at the foot of the panel and of the copied report).
- **Calibration:** `InspectorCalibration` (CI gate) scores each confidence level against labelled truth; see `docs/INSPECTOR_CALIBRATION.md` (synthetic corpus plus seven real recordings).

## Windows app (trial)

`desktop/` builds Master Room for Windows from the same engine source as the phone (`app/src/main/java/.../engine`
and the jump3r MP3 code), compiled as plain Java; nothing in `app/` changes.

- **Build 1:** open or drop a song (WAV and MP3 in Java; FLAC, M4A, AAC, OGG, Opus, AIFF, WMA through the bundled
  FFmpeg), pick style and loudness, master Clean, Warm and Punch, and see loudness, true peak, the check and the
  streaming check (MP3 320, MP3 128 and AAC 256, as on the phone). Takes, MP3s and the session sheet go to
  `Documents\Master Room\<song>\<date time>\` (or the folder chosen with Change). Command line: `"Master Room.exe"` is the window;
  `"Master Room CLI.exe" --master song.wav [--style ROCK] [--level -14] [--out folder]` runs headless.
- **Same sound as the phone:** `desktop/check/DesktopCheck.java` masters a test song through the app and through
  the engine directly and requires byte-identical 24-bit and 16-bit files, plus loudness, ceilings, MP3, FLAC and AAC.
- **CI:** `.github/workflows/build-windows.yml` compiles and checks on Windows, packages a portable app with Java
  and FFmpeg included (`MasterRoom-Windows-<version>.zip`, and an MSI when WiX is available) and screenshots the window.
  The app is not code-signed: Windows SmartScreen asks once (More info → Run anyway).
- **Build 2, listening:** after a round, play the Original and the three takes against each other. Switching keeps
  your place and crossfades over one 2048-sample block; level match (on by default, playback only) uses the phone's
  rule, so every version plays at the masters' level and the original comes up only as far as its peak allows. The
  PLAYS AT column shows each trim. Keys: Space play/pause, 1-4 versions, M level match, arrows 5 s, Home to start.
  Blind test as on the phone: shuffled, names hidden, matched; pick, then see which it was. Picks are added to
  `Documents\Master Room\blind test picks.txt`. `PlayerCheck` checks matching, crossfades and exact playback.
- **Build 2.1:** rounds go to the Documents folder Windows actually uses (it can be moved to OneDrive or another
  drive), and **Change** next to Master picks any other folder (remembered).
- **Build 3, console:** a column beside the results with the phone's loudness arc (gold target mark; at rest the
  selected version's measured loudness, playing: momentary loudness of what you hear), integrated / true peak / range
  readings, and the LIGHTS (live spectrum) and TONE (original and take against the style's target) views. The
  waveform follows the selected version. Everything is measured from the audio being heard, lined up with the sound
  card's position; numbers stay hidden in the blind test. Blind picks are also kept in the phone's taste format
  (`taste.txt`) for a Yours take later.
- **Build 4, stems:** **Open stems** (or drop the WAVs, or Stem Studio's ZIP); each file is placed by the stem word in
  its name. The STEM BALANCE view shows the phone's auto balance in words, with solo (listening only), mute (also in
  the master) and 0.5 dB nudges per stem; Back to auto returns to the app's balance. Play hears the balance live
  through the console. Master renders exactly as the phone does: the stems summed as they came are the source, then
  vocals and other instruments are treated on their own, the stems balanced (with the vocal rides) and mastered.
  `StemCheck` requires the takes to be byte-identical to the phone's engine sequence. CLI:
  `"Master Room CLI.exe" --master --stems <WAVs or ZIP>`.
- **Build 4.1, Suno stems:** Suno's download (numbered files such as `7 Vocals.wav`, `6 Backing_Vocals.wav`, extra
  stems, the full mix as `0 Song Name.wav`, 32-bit float, ZIP sizes only in the central directory) now loads: the
  full mix is left out and gives the title; Vocals + Backing Vocals, Drums + Percussion, and FX, Synth, Sample,
  Strings and the like into Other are added sample for sample into one float WAV each; Keyboard goes with Piano;
  a core stem a set lacks is stood in for by silence (never given a level). All of it is listed on the session sheet.
- **Build 4.2:** Suno downloads that start with a stem (`0 Lead Vocals.wav`, no full mix) keep it: only a number-0 file
  that names no stem is taken for the full mix. Numbered sets take the title from the ZIP or folder name.
- **Build 4.3, every file its own row:** Stem Studio's 4 to 6 stems and Suno's up to 12 each get a row with solo, mute
  and a level (more than six in two columns), and the live player plays each file on its own. The auto balance still
  decides per engine stem (Vocals, Drums, Bass, Other…) and every file of that stem shows the level it got. Set by
  hand, a stem made of several files is the unmuted files added at their own levels; the sheet lists them.
- **Build 5, references, album and saving (from the phone):** TONE FROM on the console shows what sets the tone;
  **Records…** keeps 3 to 5 reference records per style (only their measured numbers) and runs album match. Album
  first, then records, then the style's built-in curve, as on the phone; an album with saved songs also sets the
  loudness, and the session sheet checks each take against it. **Save take** writes the selected take as tagged
  release files (24-bit and 16-bit WAV with LIST INFO, MP3 320 with ID3, plus the sheet) into `Saved`, adds it to the
  album and counts it for the taste. After 8 picks a **Yours** take (blend of your picks) joins every round. With
  records or an album, the console compares the selected take on punch, low end and width, and names the closest.
  The meter shows the ceiling. Kept in `%APPDATA%\Master Room` in the phone's file formats.
- **Build 6, picks up where you left off:** the app opens on the last round (takes ready to play) and on the stems
  that were open, with a by-hand balance and mutes as they were left; the round is kept as `round.properties` in its
  folder (numbers and file paths only), and anything moved or deleted is simply left out. Mastering the same song
  or stems again keeps the round before beside the new one (marked EARLIER, with its settings, e.g. "Rock -14"), as
  on the phone. **+ COMPARE A MASTER** brings in a master made elsewhere (Stem Lab, another tool), converted to the
  song's sample rate if needed, measured like the takes and played level-matched with them. The app has its own
  icon (the console's loudness arc), on the window, the program and the installer.
