# Isolated Android trial packaging

This branch is a distributable test-package branch only, based on the validated genre-shortcut prototype. Do not merge its package identity into the ordinary app. The original release and installed package remain unchanged.

- Application ID: com.dennis.masterroom.genretrial (separate app from com.dennis.masterroom.trial).
- Label: Master Room Genre Trial.
- Version: 0.9.4-genre-shortcuts-trial (33).
- Same existing repository test signing key, Android only; not production signing.
- Fresh app preferences and private session storage. Import songs separately. No migration or shared saved take data. Exports may be visible in the shared music/downloads area, as usual.
- Same engine, genre logic, restoration, export, codecs, and mastering source as prototype da24786bee2d44eb293cb7bf7ff1e041d0756d13. No changes to original release workflows.

The read-only branch-specific workflow verifies the APK identity and signature, runs bundled-codec host regression suites and actual trial-package Android emulator tests, then gates the checked APK artifact on both successful jobs. The artifact contains the APK, its SHA-256, package details and signing verification. No GitHub release is created and no APK is deployed automatically. Device listening and real-recording results remain separately scoped; do not call this a production release.
