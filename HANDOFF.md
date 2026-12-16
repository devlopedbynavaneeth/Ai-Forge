# AIForge Android: handoff for Agent 2

## Files
- app/src/main/java/com/aiforge/MainActivity.kt: Compose UI (Planner agent)
- app/src/main/java/com/aiforge/Engine.kt: Inspector, Coder, Patcher (no root)
- app/build.gradle.kts, AndroidManifest.xml, root Gradle files
- .github/workflows/build.yml: builds the APK on GitHub

## Progress
- Written: import, inspect, app list, resource search, text/color/PNG overlays,
  add/remove app, boot animation, build to Download
- NOT compiled or run yet

## Needs
- arm64 phone, Android 10+, no root; free space several times the image size
- Unlocked bootloader to boot the patched image (e.g. through DSU)
- Raw ext4 image (no sparse, no EROFS)
- libe2fsck.so, libresize2fs.so, libdebugfs.so: built by the GitHub workflow
- Optional arm64 Android aapt2 as app/src/main/jniLibs/arm64-v8a/libaapt2.so
  (not included; without it, text/color/image changes are unavailable)

## Next
1. Build with the workflow and fix compile errors (nothing has been compiled yet).
2. Test on a copy of a GSI; check file labels, then `adb shell cmd overlay list` after DSU boot.
3. Desktop version's local AI search is not ported.
