# HubVault

**Chunked, optionally encrypted file storage on GitHub — a Drive-like vault that keeps your files in a repository you own.**

HubVault is a Java-only Android app. Pick a GitHub repository, and HubVault turns it into
file storage: every file is split into fixed-size chunks, optionally encrypted with
AES-256-GCM, uploaded as Git blobs, and published in a **single atomic commit** (chunks +
manifest). Folders are first-class: create nested folders, upload files into the current
folder, upload a whole device folder tree (recreating nested and empty folders), browse
with a breadcrumb bar, move items/folders, and download a whole folder back to device
storage with every file verified byte-for-byte.

The app has no server of its own. Everything goes directly from your phone to
`api.github.com` over HTTPS with your personal access token, which is encrypted on-device
with an Android Keystore key.

## Screenshots

| Onboarding | Vault setup | Library (folders) |
|---|---|---|
| ![Onboarding](docs/screenshots/onboarding.png) | ![Vault setup](docs/screenshots/vault-setup.png) | ![Library](docs/screenshots/library.png) |

| Folder browsing | Upload options → folder | Folder upload options |
|---|---|---|
| ![Folder browsing](docs/screenshots/folder-browsing.png) | ![Upload options](docs/screenshots/upload-options.png) | ![Folder upload options](docs/screenshots/folder-upload-options.png) |

| Item detail | Passphrase prompt | Verify success |
|---|---|---|
| ![Item detail](docs/screenshots/item-detail.png) | ![Passphrase prompt](docs/screenshots/passphrase-prompt.png) | ![Verify success](docs/screenshots/verify-success.png) |

| Transfers (folder labels) | Folder downloads | Download success |
|---|---|---|
| ![Transfers](docs/screenshots/transfers.png) | ![Folder download transfers](docs/screenshots/folder-download-transfers.png) | ![Download success](docs/screenshots/download-success.png) |

| Settings (music guidance) |
|---|
| ![Settings](docs/screenshots/settings.png) |

All screenshots were captured on the verification device (moto g play 2026, Android 16,
720×1604 @ 220 dpi).

## Features

- **Saved vaults** — label, owner, repository, branch (default `main`), storage prefix
  (default `hubvault`). Add/edit/delete/switch active, validate with
  `GET /repos/{owner}/{repo}` + push permission, actionable 401/403/404/rate-limit/network
  errors, optional “Create private repo” helper, clear-token action. Tokens are stored
  wrapped by an AndroidKeyStore AES-256-GCM key and never logged.
- **Drive-like folders** — breadcrumb path bar with Up and tap-to-jump, folders listed
  before files with counts, New folder, Rename, Move to… (cycle-safe), Delete
  (non-recursive refused when non-empty; recursive removes the whole subtree atomically).
- **Chunked upload via SAF** — multi-file picker (`ACTION_OPEN_DOCUMENT`) with persistable
  permissions, configurable chunk size (256 KiB, 512 KiB, 1 MiB default, 2 MiB, 4 MiB)
  recorded per file, manifest last in one `tree → commit → ref` update, bounded blob
  concurrency 2–4, conflict re-parenting retries, rate-limit backoff and resumable
  sessions.
- **Upload folder** — pick a folder tree with `ACTION_OPEN_DOCUMENT_TREE`; HubVault
  recreates the nested hierarchy (including empty folders, Unicode names) inside the
  current folder and queues every file with progress/queued counts. Deep trees, unknown
  sizes (`-1` → descriptor length or stream byte count), and skipped unreadable entries
  are handled.
- **Download & restore / Verify** — `ACTION_CREATE_DOCUMENT`, chunk-by-chunk streaming
  with bounded prefetch (never loads the whole file into memory), per-chunk SHA-256 + GCM
  tag + whole-file SHA-256 verification, partial-output deletion/truncation on failure
  with the exact reason, and Open/Share on success. Verify re-downloads everything
  without writing a file.
- **Download folder** — pick a destination tree with `ACTION_OPEN_DOCUMENT_TREE`;
  HubVault recreates the nested folders and queues a verified download for every file.
- **Optional AES-256-GCM encryption** — per-file random 16-byte salt and 8-byte nonce
  prefix, PBKDF2-HMAC-SHA256 with 210,000 iterations, IV = noncePrefix‖index, AAD binding
  file id + chunk index, 128-bit tag appended to each chunk. Clear wrong-passphrase /
  tampered-data errors; passphrase never uploaded or logged; optional remembered
  passphrase wrapped in Android Keystore. Empty files are supported (one zero-byte chunk,
  a 16-byte GCM tag when encrypted); Unicode names are preserved.
- **Durable transfers** — SQLite queue with statuses `QUEUED/RUNNING/PAUSED/FAILED/
  COMPLETED/INTERRUPTED`, per-chunk durable progress/session updates, folder labels,
  pause/resume/cancel/retry, process-death recovery, completed history with clear action,
  foreground `dataSync` service with a progress notification and Pause/Cancel actions.
- **Settings** — default chunk size (with 4 MiB recommendation for music libraries),
  default encryption toggle, remembered passphrase management, access-token pointer/clear
  action, library cache refresh/clear, about (version + protocol `hubvault/1`).
- **Polished dark UI** on the custom XML design system (no Material dependency):
  edge-to-edge insets, 44 dp touch targets, content descriptions, loading/empty/error
  states, rotation/process-death-safe state.

## How it works

```
<prefix>/files/<fileId>/manifest.json      manifest v1 (optional folderId)
<prefix>/files/<fileId>/chunks/000000.bin  chunk 0 (or ciphertext‖GCM tag)
<prefix>/folders/<folderId>.json           folder marker (hubvault-folder/1)
<prefix>/.hubvault                         empty-repo bootstrap marker
```

1. The file is read in order; each chunk is hashed (and encrypted if enabled) and
   uploaded with `POST /git/blobs`.
2. Once every chunk blob exists, the manifest blob is created last.
3. One `POST /git/trees` (based on the current head tree, chunks followed by the manifest)
   → `POST /git/commits` → `PATCH /git/refs/heads/<branch>` publishes everything
   atomically. A concurrent commit causes a 422/409 conflict; HubVault re-reads the fresh
   head and re-parents the same changes with bounded retries, preserving the other
   writer's files.
4. Folder operations are single-marker commits; deleting a folder or a file is one
   atomic commit of `sha:null` tree entries. An empty repository is bootstrapped through
   the Contents API because GitHub's Git Data API rejects writes before the first commit.
5. Downloads fetch chunks in order through a bounded prefetch, verify the GCM tag and
   per-chunk plaintext SHA-256, write to the destination, then verify the whole-file
   SHA-256 before committing the output.

Full wire format, crypto construction, retry rules and session schema:
[docs/PROTOCOL.md](docs/PROTOCOL.md). Module/package/threading/DB design:
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Install

Build the debug or release APK and install it with adb:

```sh
scripts/setup-env.sh --write      # detect local SDK/JDK, writes local.properties (never committed)
scripts/build.sh                  # :app:assembleDebug -> app/build/outputs/apk/debug/app-debug.apk
scripts/install.sh                # installs + launches on adb 127.0.0.1:5555 (or ADB_SERIAL)
```

Release APK: `scripts/build.sh :app:assembleRelease` →
`app/build/outputs/apk/release/app-release.apk`. Release builds use the debug signing key
unless a local, uncommitted `keystore.properties` is present (template convention).

Requirements: JDK 17+ (JDK 21 used here), Android SDK platform 34 and build-tools
35.0.1, an arm64 host or device with the SDK's arm64 aapt2 (scripts pass the override
automatically), adb. On this host: Java 21 at `/usr/lib/jvm/java-21-openjdk-arm64`, SDK
at `/root/android-sdk`. No SDK/aapt2 paths are committed in Gradle files, and Gradle
files are Groovy DSL only.

## Build, test and verify

```sh
scripts/build.sh :core:test      # pure-JVM JUnit 4 suite
scripts/build.sh                 # debug APK
scripts/build.sh :app:assembleRelease
scripts/build.sh :app:testDebugUnitTest   # app presentation-rule tests
scripts/e2e.sh                   # real GitHub E2E (token from `gh auth token`)
```

`scripts/e2e.sh` creates the private repository `CodyEdwin/hubvault-e2e` if missing
(never echo-prints the token), and runs `RealGitHubE2ETest` with `--rerun-tasks`. The
suite covers a 10 MiB plaintext round-trip, an 8 MiB encrypted round-trip, wrong
passphrase, encrypted and plaintext tampering, empty files, Unicode names, simulated
mid-upload failure + resume with byte-identical ciphertext, a real non-fast-forward
conflict retry with a concurrent writer, nested folders (Music/Artist/Album, `.mp3`-named
binary files, empty folders, file move, reassembly, non-recursive refusal, recursive
delete) and cleanup. See [docs/VERIFICATION.md](docs/VERIFICATION.md) for recorded
evidence.

## GitHub PAT and vault setup

1. Create a personal access token on GitHub:
   - **Classic token:** scope `repo` (needed for private repositories, Contents API and
     Git Data API read/write).
   - **Fine-grained token:** select the target repository and grant **Contents** and
     **Git refs** (or equivalent “read and write” repository content) access; push
     permission is required for uploads and folder operations.
2. In HubVault tap **Add vault**, enter a label, the repository owner and name, branch
   (default `main`), storage prefix (default `hubvault`) and paste the token. **Test
   connection** validates the repository and push access; **Save vault** stores the
   coordinates in SQLite and the token wrapped in Android Keystore.
3. No repository yet? **Create private repo** calls `POST /user/repos` with the token and
   fills owner/repository on success. Existing empty repositories are supported: the
   first upload initializes the branch through the Contents API with a small
   `<prefix>/.hubvault` marker.
4. Use a **private repository**. Metadata (names, sizes, folder names) is not encrypted;
   anyone with push access can change repository contents.

Tokens can be cleared per vault (Edit vault → **Clear saved token**, or Settings →
Access tokens → Clear active vault token). The app never logs tokens or passphrases.

## Music library guide (honest sizing and limits)

You can use HubVault to back up a music collection — the app was exercised on device with
multi-megabyte `.mp3`/`.m4a` files and nested `Artist/Album` folders — but GitHub is not a
CDN, so plan around its limits:

- **Repository size:** keep each HubVault repository at or under **~1 GiB (soft
  recommendation)**. GitHub has repository size guidance and hard per-file limits; large
  repositories make every clone/fetch heavier. Spread big libraries across multiple
  private repositories (one per artist/genre/decade).
- **Chunk overhead:** the stored size of a file is `size + 16 bytes × chunkCount` when
  encrypted (GCM tag per chunk), plus a small manifest (~100–200 bytes per chunk for
  SHA/blob entries). With 4 MiB chunks the overhead is tiny (~0.4 ppm + manifest).
- **API requests:** every chunk is one `POST /git/blobs` on upload and one
  `GET /git/blobs` on download/verify; every file adds manifest/tree/commit/ref requests.
  With 4 MiB chunks a 1 GiB library needs roughly 256 blob uploads + a few hundred
  metadata/ref requests; with 1 MiB chunks it is ~1,024 blob uploads. **Choose 4 MiB for
  large music libraries** (Settings → Default chunk size) to cut API calls; downloads
  prefetch at most two chunks (≤ 8 MiB of buffers).
- **Rate limits:** GitHub allows 5,000 requests/hour for classic tokens (lower or shared
  with other apps). When a rate limit is hit, HubVault honours `Retry-After` and
  `X-RateLimit-Reset`: waits up to 60 seconds are retried automatically inside the
  foreground transfer; longer waits fail that transfer with the reset time shown in the
  UI (“GitHub rate limit reached. Try again after HH:mm.”) while the rest of the queue
  remains durable and can be retried later.
- **Git history:** uploaded chunks are committed to the repository; deleting a file
  removes it from the current tree in one commit, but the blobs remain in Git history.
  Every new upload adds blobs to history, so a repository used for frequent large
  replacements grows faster than the current tree size. Use one repository per stable
  collection instead of repeatedly replacing large files.
- **What it is not:** HubVault is backup/storage, not a streaming player; there is no
  background media streaming, and downloads must complete and verify before playback.

## Honest limits

- **Metadata is not encrypted.** File names, sizes, SHA-256 digests, chunk layout and
  folder names are stored in plaintext JSON in the repository. Only chunk contents are
  encrypted.
- **Repository writers can tamper.** There is no signature over manifests. Encrypted
  chunks fail GCM authentication if modified (and the AAD binds file id + index), and
  plaintext chunks fail per-chunk SHA-256, but someone with push access can delete or
  consistently replace a whole file/manifest. Protect your GitHub account and use a
  private repository.
- **Lost passphrase = unrecoverable data.** There is no backdoor or recovery; a wrong or
  missing passphrase fails with a clear GCM authentication error.
- **GitHub is not a CDN.** Respect repository size, bandwidth and API rate limits; do not
  hotlink or abuse it to serve files publicly.
- **Deleted files are hidden, not erased from history.** Old blobs may remain reachable
  through Git history until GitHub garbage-collects unreachable objects.

See [docs/ROADMAP.md](docs/ROADMAP.md) for deferred polish and
[CHANGELOG.md](CHANGELOG.md) for release notes.

## License

MIT — see [LICENSE](LICENSE).
