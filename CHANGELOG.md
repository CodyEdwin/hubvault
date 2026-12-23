# Changelog

All notable changes to HubVault are documented here. Format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions use
[Semantic Versioning](https://semver.org/).

## [0.1.0] — 2026-12-23

First public release. Java-only Android app (minSdk 26, target/compileSdk 34) with a
pure-JVM `:core` library and a thin Android `:app` shell.

### Added

- **Vaults** — saved connections `{label, owner, repo, branch="main", prefix="hubvault"}`;
  add/edit/delete/switch active; validation via GitHub API (repository + push permission);
  actionable 401/403/404/rate-limit/network errors; “Create private repo” helper; empty
  repository bootstrap; Android Keystore AES-256-GCM encrypted PAT storage (per vault)
  with clear-token actions.
- **Chunked uploads** — SAF multi-file picker with persistable permissions, chunk sizes
  256 KiB / 512 KiB / 1 MiB (default) / 2 MiB / 4 MiB, UUID file ids, manifest v1,
  `<prefix>/files/<id>/chunks/NNNNNN.bin`, bounded blob concurrency 2–4, single atomic
  `tree → commit → ref` publish with manifest last, conflict re-parenting retries,
  rate-limit/5xx backoff and resumable sessions with byte-identical ciphertext.
- **Optional AES-256-GCM encryption** — PBKDF2-HMAC-SHA256 210,000 iterations, per-file
  16-byte salt and 8-byte nonce prefix, IV = noncePrefix‖uint32BE(index), AAD binding
  `hubvault/1:<fileId>:<index>`, 128-bit tag; clear wrong-passphrase/tamper errors;
  passphrase memory handling, optional Keystore-wrapped remembered passphrase.
- **Library** — offline SQLite cache, search, sort, pull-to-refresh, stats, empty/error
  states, item detail with metadata, Verify, Copy path and atomic Delete.
- **Download & restore** — `ACTION_CREATE_DOCUMENT` destination, streaming chunk
  verification (GCM tag + SHA-256) and whole-file SHA-256, bounded prefetch, partial
  output deletion/truncation on failure, success dialog with Open/Share.
- **Folders (Drive-like browsing)** — backward-compatible optional `folderId` in manifest
  v1; folder markers at `<prefix>/folders/<folderId>.json`
  (`hubvault-folder/1`); breadcrumb path bar with Up and jump; folders listed before files
  with counts; New folder, Rename, Move to… (cycle-safe), Delete folder (refuses non-empty
  unless recursive; recursive removes descendant folders + items atomically); file menu
  with Open, Move to…, Delete file; Move item rewrites only the manifest in one commit.
- **Upload folder** — SAF `ACTION_OPEN_DOCUMENT_TREE` traversal (depth cap 32, loop guard,
  Unicode names, empty folders, unknown-size fallback) recreates the nested hierarchy
  inside the current folder and queues every file with progress/queued counts and folder
  labels on transfers.
- **Download folder** — SAF `ACTION_OPEN_DOCUMENT_TREE` destination; recreates nested
  folders and queues a verified download per file; Transfers show folder path labels.
- **Durable transfers** — SQLite queue and history with `QUEUED/RUNNING/PAUSED/FAILED/
  COMPLETED/INTERRUPTED`, per-chunk durable session/progress updates, pause/resume/cancel/
  retry, process-death recovery, foreground `dataSync` service notification with
  Pause/Cancel actions, completed history clearing.
- **Settings** — default chunk size (4 MiB recommended for large music libraries),
  default encryption, remembered passphrase management, access-token pointer/clear,
  library cache refresh/clear, about (version + protocol `hubvault/1`), music-library
  sizing/rate-limit guidance.
- **UI** — custom XML dark design system from the reich-root-explorer template, optimized
  for 720×1604 @ 220 dpi, edge-to-edge insets, 44 dp touch targets, content descriptions.
- **Verification** — 85 `:core` JUnit 4 tests (planner, manifest, crypto, layout/path
  safety, retry/backoff, REST transport, in-memory fake, folder protocol, resume,
  conflict, delete, verify); 3 app unit tests; env-gated real-GitHub E2E suite
  (`scripts/e2e.sh`) including nested-folder scenarios; device verification with
  screenshots in `docs/screenshots/`.
- **Docs** — README, `docs/PROTOCOL.md`, `docs/ARCHITECTURE.md`, `docs/VERIFICATION.md`,
  `docs/ROADMAP.md`, `AGENTS.md`.

### Fixed

- **Second upload was impossible after the first upload** — the Upload action lived only
  in the empty state, which disappears once the library has files. The library now has a
  persistent action row (New folder / Upload files / Upload folder) whenever a vault is
  active, covered by `LibraryUiModelTest` and device-verified with consecutive uploads.
- **Empty repositories** — GitHub rejects Git Data API writes on empty repositories and
  404s the canonical empty tree / empty-result tree updates. HubVault bootstraps via the
  Contents API with `<prefix>/.hubvault`, handles the canonical empty tree without
  fetching it, keeps the marker when a delete would empty the repository, and polls ref
  reads briefly after writes to avoid stale-head reads on real GitHub.

### Known limitations

- Metadata (names, sizes, hashes, folder names) is not encrypted; manifests are not
  signed.
- A lost passphrase cannot be recovered.
- GitHub repository size, bandwidth and API rate limits apply; see README music-library
  guidance (soft ~1 GiB per repository recommendation, 4 MiB chunks for large libraries).
- Deleted files are removed from the current tree but their blobs remain in Git history.
