# Own file index, in memory only

Search, categories and recently changed files work on a list that clearfiles reads from the storage itself when the app is opened. The list lives in memory and is written nowhere. After each action of the app only the changed paths are read again.

## Considered Options

- **Android's media database**: learns about changes by other apps only when they report them, and treats hidden folders and folders with a `.nomedia` file differently. Results would not match what the folders show.
- **Own database**: a second record that can become outdated, and it would store file names permanently in the app.

## Consequences

Every cold start reads the whole storage again, and there are no results until the first pass is complete. Changes by other apps appear with the next pass, at the earliest one minute after the last one.
