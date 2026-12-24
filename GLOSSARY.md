# clearfiles

A file manager for Android that finds, shows, organizes and cleans up the files on a device. German terms used in the app are given in brackets.

## Places

**Volume** (Speicher):
A separate storage of the device: internal storage, an SD card or a USB drive.
_Avoid_: Drive, disk, memory

**Locked folder** (Gesperrter Ordner):
A folder that Android closes to every file manager, such as another app's folder under `Android/data`.
_Avoid_: Protected folder, encrypted folder

**Encrypted folder** (Verschlüsselter Ordner):
The one folder whose files can only be read after unlocking with fingerprint or PIN. It is unrelated to a **Locked folder**.
_Avoid_: Vault, safe, locked folder

**Favorite** (Favorit):
A folder the user has marked for quick access.
_Avoid_: Bookmark, shortcut

**Category** (Kategorie):
All files of one kind, such as images or documents, regardless of the folder they are in. "Downloads" on the **Start page** is a folder and "Recently changed" a selection by date; neither is a category.
_Avoid_: Library, collection

**Start page** (Startseite):
The screen clearfiles opens with. It leads to search, categories, favorites, the volumes and the trash.
_Avoid_: Home, dashboard

## Finding

**Filter** (Filter):
A condition on kind, size or date of change that narrows down a search. Filters show files only, no folders.
_Avoid_: Facet, tag

## Deleting

**Trash** (Papierkorb):
The place on a **Volume** that holds its deleted files until their **Retention period** ends. Every **Volume** has its own.
_Avoid_: Recycle bin, archive

**Trashed item** (Gelöschtes Element):
A file or folder in the **Trash**, together with its original place and the time it was deleted.

**Retention period** (Aufbewahrungsfrist):
The 30 days a **Trashed item** is kept before it is **Purged**.

**Purge** (Endgültig löschen):
To remove a **Trashed item** for good. It cannot be restored afterwards.
_Avoid_: Delete, clean

**Restore** (Wiederherstellen):
To move a **Trashed item** back to its original place, at any time during the **Retention period**.
_Avoid_: Undo, recover

**Undo** (Rückgängig):
To reverse the last move, rename or deletion within a few seconds of doing it. After a move to another **Volume**, the copy goes to the **Trash** there.
_Avoid_: Restore

## Moving files

**Name conflict** (Gleicher Name):
A file or folder with the same name already exists at the destination of a copy or move. The user keeps both, replaces or skips.
_Avoid_: Duplicate

**Duplicate** (Doppelte Datei):
A file whose content is identical to that of another file, whatever their names.
_Avoid_: Copy, name conflict
