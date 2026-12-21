# All files access as the only storage path, from Android 11

clearfiles relies on Android's all files access (`MANAGE_EXTERNAL_STORAGE`) and supports Android 11 (API 30) and newer, although the other clear apps start at Android 8. A file manager needs the root of internal storage and the Download folder, and the system folder picker grants neither from Android 11 on. Without the permission the app only explains it and offers it again.

## Considered Options

- **Android 8 and newer**: rejected, because older versions use a different storage permission. Every delete and move would need a second code path and its own tests.
- **Limited mode through the folder picker**: rejected, because it is a second storage layer for a poor experience.

## Consequences

Google Play must approve the permission through a declaration with a video, also for test tracks, and this can take several weeks. Other apps' folders under `Android/data` and `Android/obb` stay closed even with it; the app shows them with an explanation.
