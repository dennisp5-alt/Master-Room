# Era and genre shortcuts — Android prototype
Base: feature/v0.9.4-restoration-evidence @ 965f5e7882fabbea5d7feb6c2659a442af475bbb.
Purpose: easier access to previously available manual blends, not new mastering curves or calibrated historical targets.

| Shortcut | Existing component weights, in primary order |
|---|---|
| 1980s New Wave | 80s Pop 40%, Synth Pop 35%, Alternative Rock 25% |
| Atmospheric Synth Rock | Synth Pop 60%, Alternative Rock 25%, Ambient 15% |
| Late-1990s Post-Grunge | Grunge 50%, Alternative Rock 35%, Soft Rock 15% |
| 1980s Arena Rock | Power Ballad 50%, Hard Rock 35%, Classic Rock 15% |
| 1990s Nashville Country-Pop | Country 60%, Country Rock 25%, Pop Rock 15% |
| 1970s Australian Country | Bush Country 55%, Classic Country 35%, Folk 10% |

The normal genre chooser gains Era & Genre Shortcuts. The list displays exact blend components and percentages and says these are starting blends. The ordinary editable blend is retained, with the primary genre and saved preference handled by setGenres as before. A changed weight or component loses its shortcut name; an exact match of order and weights regains it. Reference records retain precedence. No engine file, export, restoration, oversampling, loudness target, protection policy, or Windows code is changed.

## Host verification 21 Dec 2026
729 assertions passed on Java 21: exact manual selection, serialization/reload, edited/primary-change labels, standard and commercial targets and source-adapted EQ, 48 ordinary genre identities and exact stereo float PCM on six paired Clean renders plus paired New Wave Warm, Punch and Preserve renders (18 full 8-second synthetic renders). Source unchanged. Original engine blobs matched the baseline. The local test-only codec linkage explicitly fails codec calls because Jump3r was unavailable; the checks establish PCM parity, not codec safety or Android behaviour. Existing genre blend suite separately rerun: all 48 checks passed.
Java 8 syntax parse passed; the shortcut helper compiled with --release 8. Android app was not built or exercised in this environment.

## Run the new host test on a full repository checkout
The test is intentionally outside the existing engine-only wildcard so the current CI does not fail to compile its UI helper dependency.
After the existing host-engine build (including bundled codec code), execute:
```sh
javac -encoding UTF-8 -cp build/host -d build/host \
  app/src/main/java/com/dennis/masterroom/ui/GenreShortcuts.java \
  tools/check/GenreShortcutChecks.java
java -Xmx3g -cp build/host com.dennis.masterroom.engine.GenreShortcutChecks
```

## Isolated Android validation
The prototype branch has a branch-only, read-permissions CI workflow limited to 35 minutes. It runs both host genre suites using the full bundled codec, Android build/lint, then the existing genre-blend UI test and a new shortcut picker UI test on API 34. It saves logs only and cannot publish or replace releases. The added Android test has been syntax-checked locally but needs emulator results. The full original build/release workflows are unchanged. CI results are pending until observed.

## Release gates
- Build Android debug and androidTest; lint and existing engine, restoration, format, UI suites must pass.
- On emulator/device, expand Genre; open shortcut list, cancel without changes, reopen and select each recipe. Verify visible name, correct three weights and primary, working-state guard, editable weights and existing manual selection. Confirm old single-genre preferences and saved blends reload; change a weight and check the custom label; clear/add reference records and verify precedence remains unchanged.
- Check small screen layout, dialog wrapping and session reports. Confirm same settings render identical PCM via shortcut and manual blend using real files. Check full-track codec/export with native codec and readback verification.
- Audition the original and selected take at matched loudness; no claim of better sound or historically correct mastering before human listening and licensed era-reference validation.
- Do not merge, replace an existing APK release, or alter DSP until gates are complete. Keep Windows out of scope.
