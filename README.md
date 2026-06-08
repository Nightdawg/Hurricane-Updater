# Hurricane Updater

A small Java Swing updater for the open-source Hurricane Haven & Hearth client.

The updater reads a remote `manifest.json` from the Hurricane repository's `Release` folder, compares it with the selected local install folder, downloads only missing or changed files, verifies SHA-256 hashes, stages replacements safely, and updates the local manifest after a successful update.

## Update source

The updater currently targets:

```text
https://github.com/Nightdawg/Hurricane/tree/master/Release
```

Raw files are downloaded from:

```text
https://raw.githubusercontent.com/Nightdawg/Hurricane/master/Release/
```

## Expected Release layout

The Hurricane repository should contain a root-level `Release` folder:

```text
Hurricane/
  Release/
    manifest.json
    hafen.jar
    hafen-res.jar
    res/
    ...
```

`manifest.json` should describe every distributable file with:

- relative path
- file size
- SHA-256 hash

See the Hurricane client repository for the Ant-side manifest generation setup:

```text
https://github.com/Nightdawg/Hurricane
```

## Important Git setting

Because the manifest depends on exact file sizes and hashes, Git must not normalize line endings inside `Release`.

Add this to the Hurricane repository's root `.gitattributes`:

```gitattributes
/Release/** -text
```

After adding it, re-add the `Release` files:

```powershell
git rm --cached -r Release
git add .gitattributes Release
git commit -m "Preserve release file bytes"
git push
```

## Features

- GUI updater built with Java Swing
- GitHub-backed `Release` folder updates
- first-time full install support
- update skipping when the client is already current
- missing/changed file detection
- parallel downloads with configurable worker count
- retry support for failed downloads
- byte-weighted download progress
- SHA-256 verification before install
- staged file replacement
- backups and rollback on failure
- configurable backup retention
- pause, resume, cancel, and cancel-and-close support
- optional stale file removal

## Settings

The updater UI exposes:

- **Install folder**: local client folder to update
- **Remove stale files**: optionally removes files no longer present in the remote manifest
- **Max parallel downloads**: default `6`, allowed range `1` to `32`
- **Backups to keep**: default `3`, allowed range `1` to `20`

Saved settings are stored in:

```text
%USERPROFILE%\.hurricane-updater.properties
```

Currently saved:

```properties
maxParallelDownloads=6
backupFoldersToKeep=3
```

## Backups

Before replacing or deleting existing files, the updater moves old copies into:

```text
.updater-backup\yyyyMMdd-HHmmss\
```

If installation fails or is canceled during file replacement, the updater restores previous files from backup and removes newly installed files that did not exist before.

After successful updates, old backup folders are cleaned according to the configured **Backups to keep** value.

## Build

This project includes an Ant build file:

```powershell
ant jar
```

The runnable JAR is produced at:

```text
build\jar\HurricaneUpdater.jar
```

The project targets Java 17.

## Run

```powershell
java -jar build\jar\HurricaneUpdater.jar
```

Choose the local Hurricane install folder, then click **Check and Update**.

## Notes for adapting to other clients

This updater can be adapted for other custom clients by changing the hardcoded repository settings and release layout in `src\Main.java`.

Look for:

```java
GITHUB_OWNER
GITHUB_REPO
GITHUB_BRANCH
RELEASE_FOLDER
```

The remote manifest format must remain compatible with the updater's expected `path`, `size`, and SHA-256 fields.

## AI assistance disclosure

This project was developed with assistance from GitHub Copilot, powered by the GPT-5.5 model, and reviewed/maintained by the project owner.
