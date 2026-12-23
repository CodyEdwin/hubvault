# HubVault Architecture

## Modules

```
:core   pure-JVM java-library (Java 17, no Android imports, JUnit 4)
:app    Android application (Java 17, Groovy DSL, no Kotlin/Compose/annotation processors)
```

`:app` depends on `:core`; `:core` depends only on `org.json` (compileOnly/reference on
JVM; provided by Android at runtime) and pure-Java OkHttp 3.14.9. Every protocol,
chunking, encryption and validation rule lives in `:core`; `:app` holds only Android
adapters, persistence, background execution and UI.

### `:core` packages

| package | classes | responsibility |
|---|---|---|
| `com.codyedwin.hubvault.core.layout` | `FileId`, `RepoLayout`, `VaultRef`, `PathSafety`, `LayoutException` | Canonical UUID parsing, validated owner/repo/branch/prefix, derived repo paths (`<prefix>/files/<id>/manifest.json`, `chunks/NNNNNN.bin`, `<prefix>/folders/<id>.json`), owned-path classification and path-safety checks |
| `core.manifest` | `VaultManifest`, `ChunkEntry`, `EncryptionSpec`, `ManifestCodec`, `ManifestException` | Immutable manifest v1 model, encoding, strict decoding and all invariants (format, ids, counts/sizes, hashes, optional `folderId`, encryption metadata) |
| `core.crypto` | `PassphraseDeriver`, `ChunkCipher`, `KeyMaterial`, `KeyCheck`, `SecureRandomBytes`, `Zeroize`, `CryptoException` | PBKDF2-HMAC-SHA256 (210,000 iterations), AES-256-GCM per chunk (`IV=noncePrefix∥uint32BE(index)`, AAD `hubvault/1:<fileId>:<index>`), deterministic resume check, key wiping |
| `core.chunk` | `ChunkSize`, `ChunkPlan`, `ChunkSource`, `ChunkSources`, `ChunkSink`, `ChunkReader`, `BoundedPrefetch`, `Sha256` | Configurable 256 KiB–4 MiB chunk planning, sequential bounded-memory streaming, SHA-256 helpers, bounded lookahead prefetch (max two chunks in flight) |
| `core.github` | `GitHubClient`, `GitHubRestClient`, `GitHubUrls`, DTOs (`RepoInfo`, `GitCommit`, `GitTree`, `GitTreeEntry`, `TreeUpdate`), `RetryPolicy`, typed `GitHubException` hierarchy | HTTPS GitHub REST client over OkHttp (Git Data API + Contents API bootstrap), URL construction, error mapping, retry/backoff, rate-limit waiting and ref visibility polling |
| `core.vault` | `VaultService`, `UploadSession`, `UploadSessionStore`, `MemoryUploadSessionStore`, `UploadOptions`, `VaultItem`, `VaultFolder`, `FolderMarkerCodec`, `VaultContents`, `LibraryListing`, `FolderDeleteResult`, `DeleteResult`, `DownloadResult`, `VerificationReport`, `TransferListener`, `CancellationToken`, `VaultException` hierarchy | All operations: list/contents, upload/resume, streaming download, verify, delete, folder create/rename/move/delete, move item; atomic publish with conflict retry; integrity checks |

Test sources mirror the packages and add `core.github.InMemoryGitHubClient` (Git-like
object store with realistic tree/commit/ref semantics, fast-forward checks, blob
0-9 and failure injection), `LocalGitHubHttpServer` (JDK loopback HTTP scripted
server for transport tests) and `core.e2e.RealGitHubE2ETest` (env-gated real GitHub
run driven by `scripts/e2e.sh`).

### `:app` packages

| package | classes | responsibility |
|---|---|---|
| root | `HubVaultApp`, `AppGraph`, `MainActivity` | Application-scoped object graph; single activity hub, navigation, SAF pickers, dialogs, edge-to-edge insets, notification permission |
| `data` | `VaultDatabase`, `VaultRepository`, `SavedVault`, `TransferRecord`, `SettingsStore`, `ErrorMessages` | SQLite (`SQLiteOpenHelper`, version 2) vaults/items/folders/transfers, repository facade around `:core`, SharedPreferences settings, actionable error text |
| `security` | `KeystoreSecretStore`, `TokenStore` | AndroidKeyStore AES-256-GCM wrapping for PATs (per vault) and the optional remembered passphrase; Keystore-invalidated entries are dropped |
| `saf` | `SafFiles`, `SafStreams`, `FolderTree`, `FolderUploader`, `FolderExporter`, `ProgressCallback` | SAF metadata/permissions, `ChunkSource`/`ChunkSink` adapters, document-tree traversal/import/export |
| `transfer` | `TransferCoordinator`, `TransferService`, `TransferActionReceiver` | Durable queue processor, foreground `dataSync` service with progress notification and Pause/Cancel notification actions |
| `ui` | `ScreenHost`, `PassphraseCallback`, `UploadItem`, `BaseScreen`, `Format`, `LibraryUiModel`, `LibraryScreen`, `ItemDetailScreen`, `VaultEditScreen`, `TransfersScreen`, `SettingsScreen`, `TransferAdapter`, `UploadDialog` | Custom XML screens/adapters/dialog helpers on the template dark design system |

## Data flow

### Vault setup
`VaultEditScreen` validates coordinates locally with `VaultRef.of`, then on the I/O
executor calls `VaultRepository.validateVault` → `GitHubRestClient.getRepo` +
`VaultService.checkRepository` (requires `permissions.push` and a non-archived repo).
`saveVault` stores coordinates in SQLite and the PAT via `TokenStore.saveToken`
(AndroidKeyStore AES-GCM, ciphertext in private SharedPreferences). Editing with a
blank token keeps the existing saved token. “Create private repo” calls
`POST /user/repos` and fills owner/repo. “Clear saved token” removes only the token;
the vault stays.

### Library refresh and offline cache
`LibraryScreen.load(true)`:
1. Synchronously reads cached items/folders from SQLite (`VaultRepository.loadCachedItems/
   loadCachedFolders`) and renders immediately; breadcrumb/children are computed from
   validated folder ids/parents (orphans fall back to root).
2. On the I/O executor calls `refreshLibrary` → `GitHubRestClient` +
   `VaultService.contents(ctx)` (one head read, recursive tree read, blob reads for
   manifests/folder markers), then replaces the cached items and folders rows in one
   transaction.
3. Failure keeps cached rows and shows an offline warning; empty cache shows a retry
   state. Invalid manifests/folder markers are skipped and reported in the warning.

`LibraryUiModel` holds pure-JVM presentation rules (search/sort and the persistent
upload-button rule) covered by JVM tests in `app/src/test`.

### Upload
`LibraryScreen` → SAF `ACTION_OPEN_DOCUMENT` (or `ACTION_OPEN_DOCUMENT_TREE` for a
folder) → `UploadDialog` (chunk size, destination folder shown, encrypt toggle,
passphrase, optional remember) → `TransferCoordinator.enqueueUpload` inserts a
`QUEUED` transfer row (folder id/path, name, size, chunk size, encryption flag) and
starts `TransferService` (`startForegroundService`).

`TransferCoordinator` has a single-thread worker. For each queued transfer it marks
the row `RUNNING`, builds a `VaultContext` from the vault coordinates + Keystore token,
and calls `VaultService.upload`/`resumeUpload` with a `DatabaseSessionStore` that
writes the session JSON and progress into the transfer row after every chunk. Core
returns the published `VaultItem`; the coordinator marks the row `COMPLETED`, caches
the item in SQLite and wipes the in-memory passphrase.

### Download / verify
`ItemDetailScreen` asks for a passphrase when the manifest is encrypted, launches
`ACTION_CREATE_DOCUMENT`, then enqueues a `DOWNLOAD` transfer with the chosen
destination URI, manifest JSON and folder label. The worker calls
`VaultService.download(ctx, id, sink, …)`; `SafSink` streams to the document, and on
any failure `abort()` closes and deletes the document (falling back to truncating it).
On success the transfer row becomes `COMPLETED`; the detail screen shows the success
dialog with Open/Share once per transfer. “Verify” runs `VaultService.verify` on the
I/O executor with no sink (re-downloads and checks everything), reporting chunk/byte
progress.

### Folders
- **Browse:** breadcrumb shows the ancestor chain (`Root / Music / Artist / Album`),
  Up navigates to the parent, tapping the breadcrumb opens a jump dialog listing the
  chain. Rows show child folders first (name + child folder/file counts), then files.
- **Folder menu:** Open, Rename, Move to…, Download folder, Delete folder. **File
  menu:** Open, Move to…, Delete file. Move pickers exclude the moving folder and its
  descendants; core also rejects cycles defensively.
- **New folder / rename / move / delete** run core operations on the I/O executor then
  refresh the library. Delete computes the cached subtree to decide whether the
  confirmation is a recursive delete; core enforces the empty/non-empty rule.
- **Upload folder:** `ACTION_OPEN_DOCUMENT_TREE` → `FolderTree.scan` walks child
  cursors on the I/O executor (depth cap 32, visited-id loop guard, Unicode names
  preserved, empty folders preserved, names sanitized for HubVault rules, unknown
  sizes resolved from AssetFileDescriptor length or a stream byte count). After the
  upload options dialog, `FolderUploader` uses one REST client to create the root
  folder and all nested folders in order via `VaultService.createFolder`, then queues
  every file into its matching folder through the coordinator (sequential backend
  uploads, folder path label stored on each transfer).
- **Download folder:** `ACTION_OPEN_DOCUMENT_TREE` destination → `FolderExporter`
  refreshes the repository listing, checks for encrypted files (passphrase prompt if
  needed), creates the folder tree under the destination via
  `DocumentsContract.createDocument`, then queues one verified download per file into
  its matching directory. Transfers show the folder path label.

### Transfers, pause/resume and process death
- Transfer rows keep direction, vault, fileId, name, mime, size, chunk size/count,
  manifest JSON, session JSON, progress/total bytes, status
  (`QUEUED/RUNNING/PAUSED/FAILED/COMPLETED/INTERRUPTED`), error, encryption flag,
  source/destination URIs, folder id/path and timestamps.
- Pause sets a cancellation flag; core throws `TransferCancelledException` at the next
  checkpoint. Uploads become `PAUSED` with the session preserved; downloads become
  `PAUSED` with partial output aborted (resume restarts that download). Cancel deletes
  an in-flight row (and wipes its cached passphrase). Retry/resume reuses the in-memory
  passphrase, else the Keystore-remembered one, else prompts.
- On application start `TransferCoordinator.recoverInterrupted()` marks any
  `RUNNING/QUEUED` rows as `INTERRUPTED` with a retry hint. Retry resumes uploads from
  their persisted session (chunk reuse) or restarts downloads; encrypted rows ask for
  the passphrase again because passphrases are never persisted in plaintext.
- `TransferService` calls `startForeground()` immediately with a low-importance
  notification (`dataSync` type) showing stage, percent and chunk count, with Pause
  and Cancel broadcast actions handled by `TransferActionReceiver`. When the queue is
  empty the service stops foreground and itself. Notification permission denial only
  hides the notification; transfers still run.

### Threading
- Main thread: view binding, dialogs, DB cache reads and small transaction updates,
  notifications.
- `AppGraph.io()` single-thread executor: validation, library refresh, folder
  scans/import/export, verify, delete/move/rename/create-folder operations.
- `TransferCoordinator` single-thread worker: one transfer at a time; upload blob
  concurrency 2–4 inside core; download prefetch uses a bounded worker pool of at most
  two in-flight chunk loads.
- OkHttp calls never run on the main thread. `TransferListener` callbacks from workers
  are marshalled to the main thread with `Handler`.

## SQLite schema (version 2)

```sql
vaults(id INTEGER PK AUTOINCREMENT, label, owner, repo, branch, prefix,
       created_at INTEGER, updated_at INTEGER)
items(vault_id INTEGER, file_id TEXT, manifest_json TEXT, manifest_blob_sha TEXT,
      cached_at INTEGER, PRIMARY KEY(vault_id, file_id))
folders(vault_id INTEGER, folder_id TEXT, name TEXT, parent_id TEXT,
        created_at TEXT, cached_at INTEGER, PRIMARY KEY(vault_id, folder_id))
transfers(id INTEGER PK AUTOINCREMENT, direction TEXT, vault_id INTEGER, file_id TEXT,
          name TEXT, mime TEXT, size INTEGER, chunk_size INTEGER, chunk_count INTEGER,
          manifest_json TEXT, session_json TEXT, progress_bytes INTEGER,
          total_bytes INTEGER, status TEXT, error TEXT, encrypted INTEGER,
          source_uri TEXT, dest_uri TEXT, folder_id TEXT, folder_path TEXT,
          created_at INTEGER, updated_at INTEGER)
```

No tokens or passphrases are stored in SQLite. Version 1 → 2 migration creates the
folders table and adds `folder_id`/`folder_path` to transfers. Backups are disabled
(`allowBackup=false`).

## Error taxonomy

- `LayoutException` — invalid coordinates/paths/ids.
- `ManifestException` — malformed or inconsistent manifest.
- `CryptoException` codes `INVALID_PARAMETERS`, `ENCRYPTION_FAILED`,
  `WRONG_PASSPHRASE_OR_TAMPERED`, `DECRYPTION_FAILED`, `KEY_DESTROYED`.
- `GitHubException` subclasses `Auth`, `Forbidden`, `NotFound`, `RateLimit`,
  `Conflict`, `Server`, `Network`, `InvalidResponse`, `Api`, `Cancelled`.
- `VaultException` codes `NOT_FOUND`, `INTEGRITY`, `ENCRYPTION`, `CANCELLED`,
  `INVALID_INPUT`, `IO`, `STORAGE`; `IntegrityException`, `ItemNotFoundException`,
  `TransferCancelledException`.
- `ErrorMessages` maps all of these to short actionable UI text (401 → replace token,
  403 → scope/push access, 404 → check repo/access, rate limit → wait until HH:mm,
  network → check connection, wrong passphrase/tamper → GCM message). Tokens and
  passphrases are never included.

## Native build template notes

Gradle 8.13 wrapper, AGP 8.6.1, Groovy DSL only, Java 17 source level, compileSdk 34,
buildTools 35.0.1, minSdk 26, targetSdk 34, arm64-v8a, low-memory `gradle.properties`
(no daemon, 512m heap, one worker). `scripts/build.sh` passes the local arm64 aapt2
override; `scripts/setup-env.sh` detects the SDK/JDK; `scripts/install.sh` installs on
the selected adb device; `scripts/e2e.sh` runs the env-gated real GitHub suite. No SDK
or aapt2 paths are committed in Gradle files.
