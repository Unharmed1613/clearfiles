# Trash as a hidden folder on each volume

Deleted files move to a hidden folder in the root of the volume they came from, so deleting is a rename and never a copy. The original path and deletion time are stored next to the files, not only in the app's database, so that a reinstalled app can still restore and purge them. Purging runs daily in the background and on app start, and touches only items that clearfiles itself recorded.

## Considered Options

- **App-specific folder under `Android/data`**: closed to other apps, but Android deletes it on uninstall, and the user's files with it.
- **Purging early when space runs low, or a size limit**: rejected, because it breaks the promise of 30 days. The app shows the size of the trash and offers to empty it instead.

## Consequences

After an uninstall nobody purges the folder until clearfiles is installed again. Other apps with all files access can read it. The debug build needs a folder name of its own, otherwise it would purge the trash of the store version.
