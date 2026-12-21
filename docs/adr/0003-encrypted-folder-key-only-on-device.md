# The key of the encrypted folder never leaves the device

The planned encrypted folder opens with fingerprint or PIN only. There is no password and no recovery code, so its key exists only on the device. The owner chose the simpler handling knowingly: after an uninstall, a defect or a factory reset the files are lost for good.

## Considered Options

- **Password plus recovery code**: would survive a reinstall or a new phone, but asks the user to choose and keep further secrets.

## Consequences

Before the first file goes in, the user must confirm a page that states this loss plainly, and the folder's settings repeat it. No support case can recover the files.
