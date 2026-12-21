# Real-recording shortcut parity runner

After the normal host compile (including the bundled codecs, AudioIntegrity, and GenreShortcuts), compile the optional real-recording runner:

```sh
javac -encoding UTF-8 -cp build/host -d build/host tools/check/RealShortcutParity.java
java -Xmx3g -cp build/host com.dennis.masterroom.engine.RealShortcutParity "/path/to/private-song.wav" SYNTH_ROCK NEW_WAVE
```

Pass one original stereo WAV and one or more shortcut enum names. The runner evaluates all six named selections against independently declared manual recipes in both tonal modes, then separately renders each requested Clean pair at -14 LUFS with conservative restoration. It compares the entire stereo float arrays and exact reported loudness and peak, tracks input fingerprints and verifies frame count, sample rate and peak limits. The existing AudioIntegrity fingerprints are shortened SHA-256 identifiers; exact sample-array comparison is the decisive render parity check. These are equivalence tests, not mastering quality scores. No songs, audio excerpts or private user source metadata are in the repository or CI. Run with material to which you have access locally. No listening claim or codec safety claim follows from PCM equality.
