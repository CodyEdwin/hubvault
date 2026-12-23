# HubVault Roadmap

Deferred polish and follow-up ideas that are **not** part of 0.1.0. Nothing here is a
hidden stub; 0.1.0 is complete without them.

## Near term

- **Persist current folder across rotation/process death** — the Library breadcrumb and
  folder navigation currently reset to root when the activity is recreated; the vault,
  tab and pushed screens are restored. Saving `currentFolderId` in the activity saved
  state would preserve the exact folder.
- **Optimistic cache updates for folder mutations** — create/rename/move/delete folder
  and move item currently re-fetch the full library listing after the commit; updating
  the SQLite cache from the core result would save one listing round-trip.
- **Batch folder creation** — `FolderUploader` creates each nested folder in its own
  atomic commit via `createFolder`; a single-tree multi-marker commit for a whole folder
  upload would cut API calls for deep trees.
- **Per-file passphrases during folder download** — a folder download uses one
  passphrase for all encrypted files; files encrypted with different passphrases fail
  individually and need a per-transfer retry from Transfers.
- **Folder download resume** — paused/interrupted downloads restart the affected file
  from byte zero (SAF output is truncated); chunk-level resume for downloads is not
  implemented.
- **Background retry scheduling** — rate-limited transfers fail with the reset time shown
  in Transfers and require the user to tap Retry after the reset; a WorkManager-style
  scheduled retry (without adding dependencies) could automate this.
- **Search across subfolders** — Library search filters the current folder only;
  recursive search and a global “all files” view are deferred.
- **Move multiple items** — file/folder move is single-item; multi-select is not
  implemented.
- **Folder path on item detail** — the detail screen shows repository paths and
  metadata; showing the human folder breadcrumb is a small polish item.

## Later

- **In-app media playback / streaming** — downloads must finish and verify before
  playback; streaming decryption is out of scope for 0.1.0.
- **Git history compaction / garbage collection guidance** — deleted files stay in Git
  history; tooling to migrate a library into a fresh repository would bound repo growth.
- **Manifest signatures** — encrypting metadata and/or signing manifests to defend
  against a repository writer replacing a whole file consistently.
- **Split-chunk uploads for very slow links** — GitHub blob creation is one request per
  chunk; no resumable single-blob upload exists.
- **App release signing** — release builds use the debug key unless a local
  `keystore.properties` is supplied; a dedicated release keystore is deployment-specific
  and not committed.
- **Instrumented UI tests** — UI flows are verified by unit tests, the JVM E2E harness
  and scripted device verification; Espresso/uiautomator test sources are not part of
  this release.
- **Lint cleanup** — triaged lint findings are documented in `docs/VERIFICATION.md`
  (mostly template theme `NewApi` attributes, `ApplySharedPref` intentional synchronous
  secret writes, and unused template drawables).

## Non-goals

- iOS/desktop clients, a server component, sharing/collaboration, Git LFS or history
  rewriting, CDN-style public hosting, Kotlin/Compose or annotation-processor
  migrations.
