# Android genre research trial 0.8.1 (isolated)
Read-only offline WAV analysis prototype, separate application ID. Does not link the Master Room DSP or render/export audio. No network permission. No model or metadata bundled. The optional intended style is only report context.

Import the two pinned official UPF/MTG Discogs-EffNet files separately:
- https://essentia.upf.edu/models/music-style-classification/discogs-effnet/discogs-effnet-bsdynamic-1.onnx
- https://essentia.upf.edu/models/music-style-classification/discogs-effnet/discogs-effnet-bsdynamic-1.json

The reference weights are subject to the MTG non-commercial license; use for personal non-commercial research only, obtain appropriate licensing before commercial use/distribution. Model or labels are never included in the distributed APK.

Select a seekable mono or stereo integer PCM WAV (16/24/32-bit; supported rates 16–192 kHz). No FLAC, lossy decode, cloud non-seekable descriptors or floating PCM in this first trial. The analysis reads up to nine non-overlapping 2.064-second sections, converts only those analysis samples to mono and 16 kHz, skips very quiet or highly cancelling patches, and abstains below three eligible sections. Section-wise activations, mean/range/counts, conservative existing-profile aliases, source checksum and timings are reported. Scores and the editorial mapping/gates are not calibrated probabilities or proven mastering recommendations. No date/era or blend weights inferred. No automatic profile selection.

Build on isolated branch with repository Gradle wrapper (only trial project). Android tests obtain official model into instrumentation-only assets at CI runtime; published APK must exclude those assets. Android emulator checks are technical synthetic tests; they do not establish genre accuracy or device-specific latency.

0.8.1: the final pinned model node is sigmoid. CPU runtime may produce tiny out-of-domain values from floating-point approximation (locally observed 1.00000012 during a synthetic sweep). Accept only finite values no more than 1e-6 beyond either endpoint, clamp only those to 0 or 1, leave all in-range scores bit-identical, and report count/range and maximum adjustment. Materially invalid or nonfinite scores still abort with class index, value, raw float bits and section time. The exact S23 Ultra failure value was not available in the first trial; this fix is not proof of the device-specific cause. Failure diagnostics are copyable. No ranking, mapping, input handling or mastering DSP changes.
