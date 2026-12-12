# Master Room v0.9.4: restoration evidence

Branch `feature/v0.9.4-restoration-evidence`. Measurements come from the headless checks listed below. Measured results are not listening results; listening is recorded separately.

## Defaults

| Stage | v0.9.4 default | How to compare |
|---|---|---|
| Whine/hum removal | On, evidence-gated | `-Dmasterroom.legacyNoise=true` gives the v0.9.3 stage |
| Resonance control | **Off.** Implementation kept | `-Dmasterroom.resonanceControl=true` or `Options.resonanceControl` turns it on; `-Dmasterroom.legacyResonance=true` gives the v0.9.3 stage |
| Top-end clean-up | On, evidence-gated (v0.9.3) | Inactive (0%) on every real recording tested |
| Click repair | Continuity limit 4.5 dB (v0.9.3) | Unchanged |
| Everything as v0.9.2 | | `-Dmasterroom.legacyRestoration=true` reproduces it bit for bit (CI identity gates) |

## Whine removal

**Evidence.** There are three independent lines of evidence:

- **Gaps:** the tone is present in real gaps and steady there. Both are read from the gaps, so together they count as one line.
- **Pitch:** the pitch is fixed.
- **Music:** the tone's level ignores the music's loudness.

The gap line is required, plus at least one other line, with nothing against. A tone that belongs to a harmonic series with a fundamental that is not a 50/60 Hz multiple is never treated. The cut is 10 dB with all three lines and 6 dB with two. A tone that can't be judged is reported and left alone.

**Gain law.**

- Full cut within 3 dB of the noise floor, so noise fluctuation can't move the gain.
- The cut eases off linearly and is fully open at 12 dB above the floor.
- 1 dB hysteresis.
- The cut opens instantly when music arrives and returns over 0.15 s.
- A smoothed level estimate was tried and removed: it added collateral change near the whine and didn't improve stability.

**Notch.** Full depth over ±2 bins. Wider and tapered profiles were measured, and none was consistently better: tapered profiles raised the 47 Hz framing product, and only a much wider ±6-bin notch lowered it, at the cost of a stronger 94 Hz product and much wider collateral.

**Remaining framing products.** STFT framing produces products at hop-rate multiples (47, 94, 141 Hz from the tone) about 50 dB below the treated tone, even with a fixed gain. Measured during active removal, they are −57 to −69 dB relative to the original whine. v0.9.3 measured −55 to −57 dB.

**Limits.**

- A pure steady sine that never stops can't be told from interference by behaviour alone.
- Quiet music masked by a whine inside the notch (20 Hz away) loses about 3 dB, against 2.8 dB in v0.9.3.
- 50 Hz hum under a bass line is left alone, because the bass contaminates the measurement.

## Resonance control

The stage compares each band against what is normal for the song. A fixed resonance is therefore never cut. What it caught in real music were mostly partials of notes (92–99.9% of candidates). No version removed synthetic transient ringing. It is off by default until its audible benefit is established.

Activity is now reported in two ways:

- the share of the song's duration with any cut deeper than 0.5 dB;
- the share of band-time cut.

The old figure divided all active frames by loud frames only, so it could exceed 100%.

## Click repair

The six missed injected clicks:

- one landed on a pluck onset;
- three were outside the continuity limit (−5.1, −5.6 and +8.7 dB);
- one was next to a drum hit;
- one was rebuilt but only reduced by 5 dB.

A higher continuity limit increases repairs on real recordings (from 1 to 4 at 6.5 dB, 7 at 10 dB) without evidence that they are genuine. The limit is kept at 4.5 dB.

## Checks

- `NoiseChecks`: v0.9.4 and `-Dmasterroom.legacyNoise=true`.
- `ResonanceChecks`: v0.9.4 and `-Dmasterroom.legacyResonance=true`.
- `RestorationChecks`: v0.9.4 and legacy.
- Plus the full existing CI suite.
