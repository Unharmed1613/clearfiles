# clearfiles „Weitere Speicher“ (Version 1.2): Bauplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** SD-Karte und USB-Stick lassen sich wie der interne Speicher durchsuchen, ordnen und aufräumen, je mit eigenem Papierkorb.

**Architecture:** `Storages` hält für jeden angeschlossenen Speicher ein Paket aus `Volume`, `Trash` und `FileIndex`; diese drei Klassen bleiben je für genau einen Speicher zuständig. `FileOperations` sucht zu jedem Pfad den passenden Speicher. Innerhalb eines Speichers wird weiter nur umbenannt, zwischen zwei Speichern kopiert und das Original in den Papierkorb gelegt.

**Tech Stack:** wie Version 1.1. Neu genutzt: `StorageManager` aus Android. Keine neue Bibliothek.

**Spec:** `clearfiles-funktionen.md` (Prio 2) und `clearfiles-entscheidungen.md` im Projektordner, `GLOSSARY.md` und `docs/adr` in diesem Repo, vor allem ADR 0002. Vorgänger: `2026-12-22-finden.md`.

## Global Constraints

- Paket `eu.clearfiles.app`, Debug `eu.clearfiles.app.debug` mit Namen „dev clearfiles“. minSdk 30, targetSdk 36, Java 17, Version 1.2 (3).
- Keine neue Berechtigung. Nie `INTERNET`, `ACCESS_NETWORK_STATE` oder `REQUEST_INSTALL_PACKAGES`.
- Dateien ändert allein `FileOperations` über den `OperationRunner`. Nichts vom Nutzer wird überschrieben oder ohne Rückfrage endgültig gelöscht.
- `core` bleibt frei von Android-Klassen. Coroutines sind erlaubt.
- Jeder sichtbare Text in `values` (Englisch) und `values-de` (Deutsch), Zahlen über `plurals`. Begriffe nach `GLOSSARY.md`. Code und Kommentare Englisch.
- Layout nur mit `start`/`end`, Dateipfade bleiben von links nach rechts. Farben nur über `LocalClearColors`. Touch-Ziele mindestens 48 dp.
- Arbeit auf dem Zweig `speicher`, abgezweigt von `finden`, sobald dort nichts mehr offen ist. Ein lokaler Commit je Aufgabe. Push und Merge erst auf Timos Wort. Das Repo ist öffentlich: keine Schlüssel, keine privaten Pfade.
- Gerätetests auf `emulator-5582`, adb immer mit `-s emulator-5582`, vorher die App im Vordergrund prüfen und den Emulator mit laufenden Sitzungen absprechen. Nur Testdateien in Ordnern namens `clearfiles-test`. Den Emulator nie zurücksetzen, geänderte Einstellungen zurückstellen.
- USB-Tests am Handy erst nach Task 6, nur mit der Dev-Version und einem Stick, den Timo dafür freigibt.

## Was Android vorgibt

Am 23.12.2026 im Android-Quellcode nachgelesen (Android 11, 12 und 16), noch nicht am Gerät geprüft:

| | SD-Karte | USB-Stick |
| --- | --- | --- |
| Pfad | `/storage/<Kennung>` | `/mnt/media_rw/<Kennung>` |
| Zugriff mit „Zugriff auf alle Dateien“ | ab Android 11 | erst ab Android 12: Unter 11 bekommt die App die nötige Gruppe `external_storage` nicht |
| direkt nach dem Erteilen der Erlaubnis | ja | nein. Android vergibt die Gruppe erst beim nächsten Start des App-Prozesses |
| Meldung `ACTION_MEDIA_*` beim Anstecken und Entfernen | ja | nein. `StorageVolumeCallback` (ab Android 12) meldet beide |
| `Android/data`, `Android/obb` gesperrt | ja | nein, dort sind es gewöhnliche Ordner |

Für beide gilt: Beim Auswerfen kann Android jede App beenden, die dort noch eine Datei offen hat. FAT32 nimmt keine Datei ab 4 GB auf. `StorageManager.getStorageVolumes()` nennt beide, `StorageVolume.getDirectory()` ist null, solange der Speicher nicht eingebunden ist.

## Mit diesem Plan neu festgelegt

Die Unterlagen lassen diese Punkte offen. Bitte beim Lesen besonders prüfen:

1. **Verschieben zwischen Speichern legt das Original in den Papierkorb.** Es wird erst kopiert, dann wandert das Original in den Papierkorb seines Speichers. Das ist sicher, auch bei einer defekten Karte, und lässt sich rückgängig machen. Der Preis: Auf dem alten Speicher wird erst Platz frei, wenn der Papierkorb geleert wird. Die Meldung sagt das. Verworfen: das Original nach dem Kopieren endgültig löschen. Das gäbe sofort Platz, bricht aber die Regel, dass clearfiles nie ohne Rückfrage endgültig löscht.
2. **Rückgängig nach so einem Verschieben** holt das Original aus dem Papierkorb zurück und legt die Kopie in den Papierkorb des Zielspeichers.
3. **Startseite:** Unter „Speicher“ steht je angeschlossenem Speicher eine Zeile mit Namen und freiem Platz. Den Namen liefert Android. Tragen zwei denselben Namen, kommt die Kennung dahinter. Entfernte Speicher verschwinden.
4. **Suche, Kategorien und „Zuletzt geändert“ gelten für alle angeschlossenen Speicher zusammen.** Treffer nennen den Speicher, wenn es nicht der interne ist. Ist einer noch nicht eingelesen, erscheinen die übrigen Treffer schon, mit einer Zeile darüber.
5. **Ein Papierkorb in der Anzeige,** auch wenn jeder Speicher seinen eigenen Ordner hat: Die Liste zeigt alles Gelöschte der angeschlossenen Speicher und nennt den Speicher. „Leeren“ leert alle angeschlossenen. Was auf einem entfernten Speicher liegt, erscheint nach dem Anstecken wieder und läuft erst dann ab.
6. **Kein Papierkorb-Ordner ohne Not:** Auf SD-Karte und USB-Stick verschwindet `.clearfiles-trash` wieder, sobald er leer ist. Sonst läge er sichtbar auf jedem Stick, der an PC oder Fernseher steckt.
7. **Entfernen während der Arbeit:** Kopieren oder Verschieben hört auf und nennt den Grund. Wer gerade in einem Ordner des Speichers ist, landet auf der Startseite.
8. **Schreibgeschützte Speicher** lassen sich ansehen, durchsuchen und als Quelle zum Kopieren nutzen. Alles andere ist dort ausgegraut.
9. **Favoriten** gehen auch auf SD-Karte und USB-Stick. Fehlt der Speicher, sind sie ausgegraut mit „Nicht angeschlossen“.
10. **USB-Stick nach der ersten Erlaubnis:** Kann clearfiles ihn noch nicht lesen, steht in der Zeile „clearfiles neu starten, um ihn zu lesen“; Antippen startet neu. Unter Android 11 steht dort, dass Android den Zugriff nicht erlaubt.
11. **Die Warnung bei wenig Platz** gilt weiter nur für den internen Speicher. Scheitert ein Vorgang am Platz, bietet clearfiles an, den Papierkorb genau des vollen Speichers zu leeren.

## Review Focus

1. Speicher wird mitten im Verschieben abgezogen: Jede Datei liegt danach vollständig an mindestens einem Ort, das Original oder sein Papierkorb-Eintrag ist nie weg (Task 2).
2. Datei ab 4 GB auf einen FAT32-Stick: verständliche Meldung vor dem Kopieren, die übrigen Dateien der Auswahl laufen weiter (Task 2).
3. Derselbe Stick kommt nach dem Abziehen zurück, inzwischen am PC geändert: Liste, Suche und Papierkorb zeigen den neuen Stand, nicht den alten (Task 3).
4. App wird im Hintergrund beendet, während ein Ordner auf dem Stick offen ist, und ohne Stick wieder geöffnet: Startseite statt Absturz oder Endlosschleife (Task 4).
5. Nutzer mit Favoriten aus Version 1.1: Nach dem Update zeigen alle auf dieselben Ordner (Task 4).

## Dateien

Unter `app/src/main/java/eu/clearfiles/app/`:

| Datei | Aufgabe |
| --- | --- |
| `core/Volume.kt` | zusätzliche Eigenschaften eines Speichers |
| `core/Storages.kt` (neu) | angeschlossene Speicher, je mit Papierkorb und Dateiliste |
| `core/FileOperations.kt` | Speicher je Pfad bestimmen, zwischen Speichern verschieben |
| `core/Trash.kt` | leeren Ordner entfernen |
| `core/Listing.kt`, `core/Favorites.kt` | mehrere Speicher |
| `data/VolumeWatcher.kt` (neu) | fragt Android nach Speichern und meldet Änderungen |
| `work/OperationRunner.kt`, `work/CopyService.kt` | Vorgänge über mehrere Speicher, Abbruch beim Entfernen |
| `BackStack.kt`, `FilesViewModel.kt`, `ClearFilesApp.kt` | Zustand |
| `ui/HomeScreen.kt`, `ui/BrowserScreen.kt`, `ui/ResultsScreen.kt`, `ui/TrashScreen.kt`, `ui/FileActions.kt`, `ui/EntryViews.kt` | Anzeige |
| `res/xml/file_paths.xml` | Öffnen und Teilen von allen Speichern |

---

### Task 1: Mehrere Speicher im Kern

**Files:** Create `core/Storages.kt`; Test `core/StoragesTest.kt`. Modify `core/Volume.kt`, `core/Trash.kt`, `core/Listing.kt`, `VolumeTest.kt`, `TrashTest.kt`, `ListingTest.kt`.

**Produces:**

```kotlin
// core/Volume.kt; Volume(root, trashName) keeps working and means the internal storage
const val PRIMARY_ID = ""
data class Volume(
    val root: File, val trashName: String,
    val id: String? = PRIMARY_ID,          // file system id; null if Android knows none
    val label: String = "",
    val isReadOnly: Boolean = false,
    val isReadable: Boolean = true,
    val hasLockedFolders: Boolean = true,  // false for USB drives
    val maxFileSize: Long = Long.MAX_VALUE,
) { val isPrimary: Boolean }
// core/Storages.kt
class Storage(val volume: Volume, val trash: Trash, val index: FileIndex)
class Storages(private val create: (Volume) -> Storage) {
    val all: StateFlow<List<Storage>>      // internal storage first, then by label
    fun set(volumes: List<Volume>): Change // keeps the Storage of every volume that is equal to before
    fun of(file: File): Storage?
    data class Change(val added: List<Storage>, val removed: List<Storage>)
}
// core/Trash.kt
fun removeIfEmpty()
// core/Listing.kt
fun list(dir: File, volume: Volume?, showHidden: Boolean): Listing   // null -> Missing
```

- [ ] **Step 1:** Zweig `speicher` von `finden` anlegen, diesen Plan committen: `Add plan for version 1.2`.
- [ ] **Step 2:** Fehlschlagende Tests schreiben:

```kotlin
// VolumeTest
hasLockedFolders = false: root/Android/data/x is neither locked nor protected, "Android" itself neither
hasLockedFolders = true: as before; the trash folders are protected in both cases
// StoragesTest, volumes /s/A and /s/AB
of(/s/A/x) == A; of(/s/AB/x) == AB; of(/s/A) == A; of(/s/C/x) == null; of(/s/a/x) == A
set([A, B]) then set([A]) -> removed == [B], and the Storage of A is the same instance
set([A]) then set([A read-only]) -> removed == [A old], added == [A new]
// TrashTest
removeIfEmptyDeletesFolder()        // only .nomedia and an empty tmp are left -> trashDir is gone
removeIfEmptyKeepsItems()           // one item -> nothing changes
removeIfEmptyKeepsForeignFiles()    // a file of someone else in it -> that file and the folder stay
putWorksAfterRemoveIfEmpty()
// ListingTest
list(dir, null, showHidden = false) == Listing.Missing
```

- [ ] **Step 3:** `.\gradlew.bat testDebugUnitTest`, erwartet: FAIL.
- [ ] **Step 4:** Umsetzen. `removeIfEmpty` löscht nur `tmp` und `.nomedia`, wenn sonst nichts im Ordner liegt, jeweils mit einfachem `File.delete()`, nie rekursiv. Der alte Kommentar in `prepare()` (temporärer Ordner auf vollem Speicher) gilt weiter: Der interne Speicher behält seinen Ordner, `removeIfEmpty` ruft nur der Runner für andere Speicher auf (Task 3).
- [ ] **Step 5:** Tests erneut, erwartet: PASS. Commit `Add support for several volumes`.

### Task 2: Dateiaktionen über Speichergrenzen

**Files:** Modify `core/FileOperations.kt`, `ClearFilesApp.kt`, `work/OperationRunner.kt`, `ui/Dialogs.kt`, Strings; Test `FileOperationsTest.kt`.

**Consumes:** `Volume`, `Trash`. **Produces:**

```kotlin
class FileOperations(
    private val trashOf: (File) -> Trash?,
    private val usableSpace: (Volume) -> Long = { it.root.usableSpace },
) {
    suspend fun move(sources: List<File>, targetDir: File, resolver: ConflictResolver,
                     isCancelled: () -> Boolean, onProgress: (Progress) -> Unit): Report
    fun crossesVolumes(sources: List<File>, targetDir: File): Boolean
    // copy, restore, delete, rename, createFolder, undo keep their parameters
}
enum class FailReason { MISSING, PROTECTED, INTO_ITSELF, EXISTS, NO_SPACE, IO, READ_ONLY, TOO_LARGE, REMOVED }
sealed interface UndoStep { /* as before, and: */
    /** [copy] is on another volume, [original] in the trash of the volume it came from. */
    data class MoveBackAcross(val copy: File, val original: TrashedItem, val source: File) : UndoStep
}
```

- [ ] **Step 1:** Die Testklasse bekommt einen zweiten Speicher `card` (`Volume(temp.newFolder("card"), ".clearfiles-trash", id = "1234-ABCD")`) mit eigenem Papierkorb und eigenem `space`. Ob zwei Ordner verschiedene Speicher sind, entscheidet allein `trashOf`, nicht das Dateisystem. Fehlschlagende Tests schreiben:

```kotlin
copyToCardUsesTempAndSpaceOfCard()       // internal space 0, card space large -> done
moveToCardKeepsOriginalInTrash()         // content and date at the target; exactly one item in the internal trash, none on the card
moveToCardReportsMoved()                 // [Moved(source, target)], undo == [MoveBackAcross]
moveFolderToCardKeepsTree()
moveToCardReplaces()                     // the occupant is in the trash of the card
undoOfMoveToCard()                       // original back in place, copy in the trash of the card, replaced file back; moved == [Moved(copy, source)]
undoWithOccupiedOldPlace()               // original comes back as "a (1).txt"
undoAfterCopyIsGone()                    // copy deleted meanwhile: the original comes back, no failure
cancelledMoveToCard()                    // source untouched, nothing at the target, tmp of the card empty
failedPlaceBringsOriginalBack()          // target name taken between copying and placing -> EXISTS, source in place, trash empty
moveWithinCardOnlyRenames()              // no progress, no trashed item
mixedSelectionMovesFromBothVolumes()
moveToCardWithoutSpace()                 // NO_SPACE, source untouched
deleteOnCardUsesTrashOfCard(); restoreOnCardGoesBackToCard()
readOnlyVolume()                         // copy from it works; copy to it, move from it, delete, rename, createFolder -> READ_ONLY, nothing changed
fileTooLargeForVolume()                  // maxFileSize = 10: 11 bytes -> TOO_LARGE before any progress; a folder containing it too; the other sources are done
removedVolumeStopsOnce()                 // delete the root of the card during the first of three files -> one failure REMOVED, the other two not tried, all sources complete
unknownVolumeIsRemoved()                 // trashOf == null -> REMOVED
```

- [ ] **Step 2:** Tests laufen lassen, erwartet: FAIL. Umsetzen:
  - Verschieben bleibt ein Durchlauf in `transfer`. Je Quelle: gleicher Speicher wie das Ziel, dann `place` wie bisher; sonst der Weg über Speichergrenzen.
  - Dessen Reihenfolge steht fest: in den temporären Ordner des Zielspeichers kopieren, `trash.put(source)`, dann `place`. Scheitert `place`, kommt das Original aus dem Papierkorb zurück. So gibt es nie einen Moment ohne vollständige Datei.
  - Platz, Größe und Schreibschutz prüfen, bevor kopiert wird. Die Vorabprüfung des Platzes zählt beim Verschieben nur Quellen von anderen Speichern.
  - Auf Speichern außer dem internen nach jeder Datei `fd.sync()`, bevor sie als fertig gilt. Sonst steht die Anzeige auf 100 %, während Android noch schreibt, und ein abgezogener Stick hat kaputte Dateien.
  - `REMOVED` gilt, wenn der Speicher unbekannt ist oder sein Hauptordner nach einem Fehler nicht mehr existiert. Danach bricht der Durchlauf ab.
  - Meldet Android beim Schreiben `EFBIG`, ist der Grund `TOO_LARGE`.
  - Damit die App weiter baut: Aufrufer auf `trashOf` mit dem einen vorhandenen Papierkorb umstellen und die drei neuen Fehlertexte aus der Tabelle in Task 5 schon hier anlegen.
- [ ] **Step 3:** Tests erneut, erwartet: PASS, auch alle bisherigen. Commit `Move files between volumes`.

### Task 3: Speicher erkennen und Vorgänge absichern

**Files:** Create `data/VolumeWatcher.kt`, `docs/adr/0005-moving-between-volumes-keeps-the-original.md`. Modify `ClearFilesApp.kt`, `work/OperationRunner.kt`, `work/CopyService.kt`, `work/PurgeJob.kt`, `res/xml/file_paths.xml`, Strings.

**Consumes:** `Storages`, `FileOperations`. **Produces:**

```kotlin
class VolumeWatcher(context: Context, private val onChange: (List<Volume>) -> Unit) {
    fun start()      // once, from ClearFilesApp
    fun refresh()    // reads the volumes again
}
// ClearFilesApp: val storages: Storages; until Task 4, volume, trash and index stay as getters for the internal storage
// OperationRunner(context, operations, storages, scope)
val isCopying: StateFlow<Boolean>            // Copy, or Move across volumes
fun volumeRemoved(root: File)
data class EmptyTrash(val roots: List<File>) : Task   // replaces the data object
```

- [ ] **Step 1:** `VolumeWatcher.refresh` liest `getStorageVolumes()` und übernimmt nur, was eingebunden ist (`directory != null`, Zustand `MEDIA_MOUNTED` oder `MEDIA_MOUNTED_READ_ONLY`):
  - interner Speicher: `isPrimary`, id `PRIMARY_ID`, Wurzel wie bisher `Environment.getExternalStorageDirectory()`, Name aus `R.string.internal_storage`
  - sonst id `storageVolume.uuid`, Name `getDescription(context)`; bei gleichen Namen „%1$s (%2$s)“ mit der Kennung
  - `hasLockedFolders` ist falsch bei Pfaden unter `/mnt/media_rw`
  - `isReadable` ist `directory.listFiles() != null`
  - `maxFileSize` ist 4.294.967.295, wenn `/proc/self/mounts` für `/mnt/media_rw/<Kennung>` den Typ `vfat` nennt; nicht lesbar oder nicht gefunden: unbegrenzt
- [ ] **Step 2:** Auslöser für `refresh`: ab Android 12 `registerStorageVolumeCallback`; unter Android 11 ein Empfänger für `ACTION_MEDIA_MOUNTED`, `_EJECT`, `_UNMOUNTED`, `_REMOVED`, `_BAD_REMOVAL` mit Datenschema `file`; überall `ACTION_USB_DEVICE_DETACHED` und jedes `resume()`. Alles auf einem Hintergrund-Thread, nacheinander.
- [ ] **Step 3:** Neuer Speicher: `trash.clearTemp()` unter dem Mutex des Runners, dann `index.refresh()`. Entfernter Speicher: laufendes Einlesen abbrechen, `runner.volumeRemoved(root)`. Kommt der Stick zurück, entsteht ein neues `Storage`, also auch eine neue Liste.
- [ ] **Step 4:** Runner:
  - `volumeRemoved` bricht Kopieren und Verschieben ab, wenn Quelle oder Ziel dort liegt. Der Bericht enthält dann genau einen Fehler `REMOVED` statt „Abgebrochen“.
  - `CopyService` läuft, solange `isCopying` gilt, mit Titel „Dateien werden kopiert“ oder „Dateien werden verschoben“.
  - Tägliches Löschen läuft über alle beschreibbaren Speicher.
  - Nach jeder Aufgabe `removeIfEmpty()` für die beteiligten Speicher außer dem internen.
  - An die Mediensuche nur Pfade melden, die nicht unter `/mnt/media_rw` liegen; USB-Sticks führt Android dort nicht.
- [ ] **Step 5:** `file_paths.xml` um `<root-path name="storage" path="storage/" />` und `<root-path name="usb" path="mnt/media_rw/" />` ergänzen. `external-path` bleibt. Der Provider ist nicht exportiert und gibt nur einzelne Dateien frei.
- [ ] **Step 6:** ADR 0005 schreiben: Punkt 1 aus „neu festgelegt“ samt verworfener Möglichkeit. Folge: Verschieben auf die SD-Karte schafft erst nach dem Leeren Platz.
- [ ] **Step 7:** Die Aufrufer von `EmptyTrash` übergeben vorerst nur den internen Speicher. `.\gradlew.bat testDebugUnitTest assembleDebug`, erwartet: BUILD SUCCESSFUL. Commit `Detect SD cards and USB drives`.

### Task 4: Zustand der App

**Files:** Modify `BackStack.kt`, `core/Favorites.kt`, `data/FavoriteStore.kt`, `FilesViewModel.kt`; Test `BackStackTest.kt`, `FavoritesTest.kt`.

**Produces:**

```kotlin
// BackStack
fun back(rootOf: (File) -> File?): BackStack?   // a folder on an unknown volume is simply left
fun without(root: File): BackStack              // drops the folders on this volume; Home if nothing is left
// core/Favorites.kt: "Größe/x" on the internal storage as before, "//1234-ABCD/Größe/x" elsewhere
fun favoritePath(volume: Volume, dir: File): String?          // also null if volume.id is null
fun favoriteDir(path: String, volumes: List<Volume>): File?   // null if the volume is not attached
fun followMoves(favorites: Set<String>, moved: List<Moved>, volumes: List<Volume>): Set<String>
// FilesViewModel
data class Favorite(val path: String, val name: String, val dir: File?, val exists: Boolean) // dir null: not attached
data class StorageRow(val volume: Volume, val space: Space?)
val storages: StateFlow<List<StorageRow>>       // replaces space
data class TrashEntry(val item: TrashedItem, val volume: Volume)
data class TrashContent(val entries: List<TrashEntry>, val bytes: Map<Volume, Long>)
data class Results(val screen: Screen, val entries: List<Entry>, val reading: List<Volume>, val isEmptyYet: Boolean) // isEmptyYet: no volume has been read
val canCopySelection: StateFlow<Boolean>        // canChangeSelection is also false on read-only volumes
fun volumeOf(file: File): Volume?
```

- [ ] **Step 1:** Fehlschlagende Tests schreiben:

```kotlin
// BackStackTest
[Home, Folder(/s/A/x/y, entry=/s/A)].without(/s/A) == [Home]
[Folder(/s/A/x)].without(/s/A) == [Home]; [Home, Folder(/r/a)].without(/s/A) is unchanged
[Home, Folder(/s/A/x, entry=/s/A)].back { null } == [Home]
// FavoritesTest
favoritePath(card, card/"a/b") == "//1234-ABCD/a/b"; favoritePath(card, card root) == null; id == null -> null
favoriteDir("a/b", [internal]) == internal/"a/b"       // favorites of version 1.1
favoriteDir("//1234-ABCD/a", [internal]) == null; with the card attached == card/"a"
followMoves: "a" moved to the card -> "//1234-ABCD/a"; "a/b" goes with it; back again -> "a", "a/b"
followMoves leaves favorites on volumes that are not attached unchanged
```

- [ ] **Step 2:** Tests laufen lassen, erwartet: FAIL. `BackStack` und `Favorites` umsetzen, erwartet: PASS.
- [ ] **Step 3:** ViewModel umstellen:
  - `volume.root` überall durch den Speicher des jeweiligen Pfads ersetzen.
  - Wird ein Speicher entfernt: `stack.without(root)`, Auswahl dort aufheben, wartende Zielwahl mit Quellen dort beenden. Den Hinweis „%1$s wurde entfernt“ nur zeigen, wenn der offene Ordner dort lag.
  - `read(orParent)` steigt nur innerhalb des Speichers auf. Ist er unbekannt, zur Startseite, aber erst, nachdem `VolumeWatcher` einmal gelesen hat.
  - Treffer: die Listen aller Speicher aneinanderhängen, dann suchen und sortieren. „Zuletzt geändert“ begrenzt auf 200 Dateien insgesamt.
  - Die Warnung bei wenig Platz nur aus dem internen Speicher und dessen Papierkorb berechnen.
- [ ] **Step 4:** Die drei Übergangs-Getter aus `ClearFilesApp` entfernen. Die Bildschirme nur so weit anpassen, dass sie mit den neuen Typen bauen; ihr Aussehen ändert erst Task 5. `.\gradlew.bat testDebugUnitTest assembleDebug`, erwartet: BUILD SUCCESSFUL. Commit `Follow attached volumes in the app state`.

### Task 5: Anzeige

**Files:** Create `res/drawable/ic_sd_card.xml`, `res/drawable/ic_usb.xml`. Modify die sechs Dateien unter `ui/`, Strings, `GLOSSARY.md`.

**Consumes:** alles aus Task 4.

- [ ] **Step 1:** Startseite: eine `PlaceRow` je `StorageRow`, Symbol nach Art (`/mnt/media_rw` USB, sonst Karte). Nicht lesbare zeigen statt des Platzes den Hinweis aus der Tabelle; „neu starten“ öffnet `MainActivity` mit `Intent.makeRestartActivityTask` und beendet den Prozess, nur wenn kein Vorgang läuft. Bei der Zielwahl sind alle lesbaren Speicher aktiv, schreibgeschützte nicht.
- [ ] **Step 2:** Ordneransicht: Titel und erster Teil der Pfadleiste nennen den Speicher. Auf schreibgeschützten sind „Neuer Ordner“ und „Hierher …“ gesperrt. In der Auswahlleiste hängt „Kopieren“ an `canCopySelection`, alles andere Ändernde an `canChangeSelection`.
- [ ] **Step 3:** Treffer: Ordnerangabe relativ zum eigenen Speicher, außer beim internen mit dessen Namen davor („SD-Karte/DCIM“). Ist `reading` nicht leer, einzeilig darüber der Hinweis je Speicher.
- [ ] **Step 4:** Papierkorb: Zeilen nennen den Speicher wie die Treffer. „Leeren“ startet `EmptyTrash` für alle angeschlossenen, beschreibbaren Speicher. Im Fehlerdialog bei `NO_SPACE` Größe und „Leeren“ nur für den Speicher, auf dem es fehlte.
- [ ] **Step 5:** Fortschritt und „Abbrechen“ auch beim Verschieben, wenn `isCopying` gilt. Texte:

| | Englisch | Deutsch |
| --- | --- | --- |
| Meldung nach Verschieben zwischen Speichern (plurals, zweiter Satz angehängt) | The originals are in the trash. | Die Originale liegen im Papierkorb. |
| Benachrichtigung | Moving files | Dateien werden verschoben |
| schreibgeschützt, Zeile | %1$s of %2$s free, read-only | %1$s von %2$s frei, schreibgeschützt |
| Neustart nötig | Restart clearfiles to read it | clearfiles neu starten, um ihn zu lesen |
| Android 11 | Android 11 doesn't let apps read USB drives | Android 11 lässt Apps keine USB-Sticks lesen |
| entfernt | %1$s was removed | %1$s wurde entfernt |
| Favorit ohne Speicher | Not attached | Nicht angeschlossen |
| Einlesen | Reading %1$s … | %1$s wird eingelesen … |
| Fehler `READ_ONLY` | Storage is read-only | Speicher ist schreibgeschützt |
| Fehler `TOO_LARGE` | Too large for this storage (4 GB at most) | Zu groß für diesen Speicher (höchstens 4 GB) |
| Fehler `REMOVED` | Storage was removed | Speicher wurde entfernt |

- [ ] **Step 6:** `GLOSSARY.md`: bei **Start page** „the internal storage“ durch „the volumes“ ersetzen; bei **Undo** ergänzen, dass die Kopie nach einem Verschieben zwischen Speichern in den **Trash** geht.
- [ ] **Step 7:** `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug`, erwartet: BUILD SUCCESSFUL, keine fehlenden Übersetzungen. Commit `Show SD cards and USB drives`.

### Task 6: Prüfung mit SD-Karte im Emulator

Android kann eine Karte von 512 MB nachbilden. Das ändert eine Systemeinstellung und wird am Ende zurückgestellt.

- [ ] **Step 1:** `adb -s emulator-5582 shell sm list-disks` muss leer sein, sonst erst klären, wem die Karte gehört. Dann `sm set-virtual-disk true`, die Kennung mit `sm list-disks` lesen, `sm partition <disk> public`. Erwartet: `sm list-volumes public` meldet `mounted`, die Startseite zeigt die Karte ohne Neustart der App.
- [ ] **Step 2:** Unter `clearfiles-test` auf beiden Speichern prüfen: kopieren und verschieben in beide Richtungen, gleicher Name mit allen drei Antworten, Rückgängig, löschen, wiederherstellen, umbenennen, Suche und Kategorie mit Treffern von beiden, Vorschaubilder, Öffnen und Teilen von der Karte, Favorit auf der Karte.
- [ ] **Step 3:** Randfälle:
  - Datei von 300 MB verschieben und dabei `sm unmount <volume>`: Meldung „Speicher wurde entfernt“, Original vollständig (Prüfsumme vergleichen). Beendet Android die App dabei, gilt dasselbe nach dem Neustart. `sm mount <volume>`: Karte wieder da, `tmp` leer.
  - In einem Ordner der Karte aushängen: Startseite mit Hinweis. In den Hintergrund, `am kill eu.clearfiles.app.debug`, aushängen, über die App-Übersicht zurück: Startseite.
  - 600 MB auf die Karte: Meldung zum Platz vor dem Kopieren.
  - Prüfen, ob `/proc/self/mounts` den Typ `vfat` liefert (Log). Falls nicht: Der Grund `TOO_LARGE` kommt dann erst beim Schreiben, im Abschlussbericht nennen.
  - 1.000 Dateien zu 10 KB auf die Karte: Dauer mit und ohne `fd.sync()` messen. Dauert es mit mehr als dreimal so lange, nur Dateien ab 1 MB einzeln sichern und die übrigen gesammelt am Ende der Aufgabe.
  - Letztes Element aus dem Papierkorb der Karte löschen: `.clearfiles-trash-debug` ist weg.
- [ ] **Step 4:** Karte abbauen: `clearfiles-test` auf beiden Speichern löschen, `sm set-virtual-disk false`. Erwartet: `sm list-disks` leer. Befunde mit Test beheben, Commit je Befund.

### Task 7: Gesamtprüfung und Abschluss

- [ ] **Step 1:** Version auf 1.2 (3). `.\gradlew.bat testDebugUnitTest lintDebug assembleRelease`, erwartet: BUILD SUCCESSFUL. `aapt2 dump permissions` auf die Release-APK: dieselben Berechtigungen wie in Version 1.1.
- [ ] **Step 2:** Update-Test: Debug-Version 1.1 mit zwei Favoriten und einem Element im Papierkorb, 1.2 darüber installieren: beides unverändert.
- [ ] **Step 3:** Startseite, Treffer und Papierkorb mit Karte prüfen: Deutsch und Englisch, hell und dunkel, von rechts nach links, Schriftgröße 200 %, TalkBack-Beschriftungen. Danach alles zurückstellen.
- [ ] **Step 4:** Unabhängiges Review des Zweigs gegen `finden`, Schwerpunkt: Verschieben zwischen Speichern, Entfernen mitten im Vorgang, veraltete Pfade. Befunde mit Test beheben.
- [ ] **Step 5:** Mit Timo am Handy (ab Android 12) und freigegebenem USB-Stick: anstecken bei offener App; Hinweis zum Neustart direkt nach dem Erteilen der Erlaubnis; kopieren, verschieben, löschen, wiederherstellen in `clearfiles-test`; Datei über 4 GB auf FAT32; während des Kopierens abziehen; Datei vom Stick öffnen und teilen. Ohne diesen Test gilt USB als nicht geprüft und Version 1.2 als nicht fertig.
- [ ] **Step 6:** Im Projektordner `clearfiles.md`, `clearfiles-funktionen.md` und `clearfiles-changelog.md` auf den Stand bringen, „neu festgelegt“ in `clearfiles-entscheidungen.md` eintragen. Dort auch die Tabelle zu Google Play berichtigen (USB-Stick erst ab Android 12) und beim Vordergrunddienst das Verschieben zwischen Speichern ergänzen. `README.md` anpassen. Commit `Finish version 1.2`.
- [ ] **Step 7:** Timo die Debug-APK, die Messwerte und die Liste der Prüfungen geben.

## Nicht in diesem Plan

Auswerfen und Formatieren aus der App (macht Android in den Einstellungen und der Benachrichtigung), Suche auf einen Speicher beschränken, Speicher ohne von Android lesbares Dateisystem, ZIP (Prio 3), Play-Eintrag, die 15 weiteren Sprachen.
