# Moving between volumes keeps the original in the trash

A move to another volume cannot be a rename. clearfiles copies the file to the other volume first, then puts the original in the trash of its own volume, and only then puts the copy in its place. If that last step fails, the original comes back out of the trash. So there is always at least one complete file, even if a card is pulled out or broken, and the move can be undone like any other.

## Considered Options

- **Deleting the original for good after copying**: would free the space at once, but breaks the rule that clearfiles never deletes for good without asking. A card that reports success and loses the data would cost the file.

## Consequences

Moving files to an SD card frees space on the internal storage only once the trash is emptied, or after 30 days. The app says so after the move. Undo puts the copy in the trash of the other volume, because the user may have changed it in the meantime.
