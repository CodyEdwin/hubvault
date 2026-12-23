# Verification record — HubVault 0.1.0

Everything below was actually run on the current workspace; nothing is projected. Commands
were run sequentially on the aarch64 host (Java 21 at
`/usr/lib/jvm/java-21-openjdk-arm64`, SDK `/root/android-sdk`, Gradle 8.13 wrapper, AGP
8.6.1, low-memory `gradle.properties`).

## 1. Pure-JVM unit tests (`:core:test`)

Command:

```sh
scripts/build.sh :core:test
```

Result: **BUILD SUCCESSFUL** — **85 tests, 0 failures, 0 errors, 1 skipped** (the skipped
test is the env-gated `RealGitHubE2ETest`, which only runs through `scripts/e2e.sh`).

| Test class | Tests | Covers |
|---|---:|---|
| `core.layout.LayoutTest` | 8 | canonical UUID parsing, path builders, owner/repo/branch/prefix validation, traversal/path safety, folder marker classification |
| `core.manifest.ManifestCodecTest` | 11 | v1 wire format, plain/encrypted/empty/Unicode round-trips, strict rejection of missing/unknown/mistyped fields, chunk count/size consistency, encryption metadata validation |
| `core.crypto.CryptoTest` | 11 | PBKDF2-HMAC-SHA256 known vectors and 210,000-iteration derivation, IV construction, AAD binding, round-trip sizes incl. empty, deterministic ciphertext, wrong passphrase GCM error, tamper/truncation/AAD mismatch, key wipe |
| `core.chunk.ChunkTest` | 5 | chunk plan boundaries, SHA-256 vectors/streaming, early EOF/trailing data, file source/sink + abort cleanup, bounded prefetch order/concurrency/failure/cancel |
| `core.github.GitHubUrlsTest` | 3 | exact REST URLs (GET/PATCH ref paths, Contents API), encoding, TLS-only base except loopback |
| `core.github.RetryPolicyTest` | 5 | exponential backoff, non-retryable errors, `Retry-After` seconds/HTTP-date, `X-RateLimit-Reset`, wait ceiling |
| `core.github.GitHubRestClientTest` | 17 | headers/auth on loopback HTTP server, repo/create-repo, refs, commits/trees, blob base64 upload/download, tree/commit/ref payloads, typed error mapping, retries with backoff, `Retry-After`/reset, ref visibility polling, dropped connection, constructor validation |
| `core.vault.VaultServiceTest` | 15 | plain upload single commit + manifest last, list/download/verify/delete, encryption wrong passphrase/missing/tamper, plain tamper/size/missing blob/whole-file mismatch, empty + Unicode, mid-upload failure + resume with identical ciphertext, publish-outage resume + changed-source detection, update-ref conflict re-parent preserving concurrent writer, empty-repo bootstrap, bounded concurrency, delete scope, untrusted manifest ids, push permission/archived, cancellation + sink abort, session serialization/options |
| `core.vault.FolderTest` | 8 | layout/marker codec + manifest `folderId` backward compatibility, nested create/list/rename/move + cycle rejection, corrupt markers skipped/not trusted, upload into folder + moveItem manifest rewrite, non-empty delete refusal, recursive delete of descendants + items, marker preserved when tree would empty, resume persists `folderId` and rejects deleted folder |
| `core.VersionTest` | 1 | protocol constant |
| `core.e2e.RealGitHubE2ETest` | 1 | skipped without env vars; run via `scripts/e2e.sh` (§4) |

App JVM presentation tests (`LibraryUiModelTest`, 3 tests) run with:

```sh
scripts/build.sh :app:testDebugUnitTest
```

Result: **3 tests, 0 failures** — upload button visible for any active vault after the
library becomes non-empty (regression for the second-upload blocker), sort modes, and
case-insensitive/null-safe filtering.

## 2. APK builds

```sh
scripts/build.sh                         # :app:assembleDebug
scripts/build.sh :app:assembleRelease
```

Result: **BUILD SUCCESSFUL**.
- `app/build/outputs/apk/debug/app-debug.apk` (debug, debug-signed by AGP)
- `app/build/outputs/apk/release/app-release.apk` (~3.1 MB; R8 off, template convention:
  debug signing unless a local uncommitted `keystore.properties` exists)
- Toolchain unchanged: Gradle 8.13, AGP 8.6.1, compileSdk 34, buildTools 35.0.1,
  minSdk 26, targetSdk 34, Java 17 source/target, Groovy DSL only, no Kotlin/Compose/
  annotation processors.

## 3. Lint (triaged)

```sh
scripts/build.sh :app:lintDebug
```

Result: **BUILD SUCCESSFUL**; report in `app/build/reports/lint-results-debug.txt` —
**3 errors, 215 warnings** (the 21 `UseAppTint` errors from an earlier run were fixed by
switching icon tinting in layouts to `app:tint`; only the template theme `NewApi` errors
remain).

Triage:
- **Template theme `NewApi` errors** (3, `values/themes.xml`: `windowLightNavigationBar`,
  `forceDarkAllowed`, `windowLayoutInDisplayCutoutMode`): inherited verbatim from the
  reich-root-explorer template design system; XML theme attributes are ignored on older
  platforms, and API 31 splash attributes live in `values-v31/themes.xml`. Not changed to
  keep the template design system intact.
- **`ApplySharedPref` warnings** in `KeystoreSecretStore`: synchronous `commit()` is
  intentional for secret writes/removals so a token/passphrase change is durable before
  the UI reports success.
- **Unused template resources / RTL / hardcoded text / accessibility warnings**: template
  drawables not all used by HubVault, and dialog/row strings kept literal in Java where
  dynamic; visible controls have content descriptions where they are icon-only.
- No `MissingPermission`, `CleartextTraffic`, `ExportedService`/`ExportedReceiver`, secret
  logging, or manifest-permission findings; `usesCleartextTraffic=false`; permissions are
  limited to `INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS`,
  `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`.

## 4. Real GitHub E2E (`scripts/e2e.sh`)

Token handling: `scripts/e2e.sh` creates the private repo `CodyEdwin/hubvault-e2e` if
missing, refuses the application repo, reads the token only from `gh auth token` into
`HUBVAULT_E2E_TOKEN` (never echoed or committed), and runs
`RealGitHubE2ETest` with `--rerun-tasks` against `main`.

Latest recorded run: **BUILD SUCCESSFUL**, all ten steps PASS, repo private, cleanup
verified (no test entries under the run prefix):

| Step | Result | Time |
|---|---|---:|
| validate private repository and push permission | PASS | 1.6 s |
| 10 MiB plaintext binary: upload, list, download, verify | PASS | 15.8 s |
| 8 MiB encrypted binary: upload, wrong passphrase, download, verify | PASS | 17.9 s |
| encrypted tamper detection + cleanup | PASS | 13.1 s |
| plaintext tamper detection + cleanup | PASS | 11.5 s |
| empty files and Unicode names (plain + encrypted) | PASS | 16.5 s |
| mid-upload failure and resume with identical ciphertext | PASS | 11.4 s |
| nested folders: create, upload mp3s, move item, reassemble, delete | PASS | 92.4 s |
| concurrent upload conflict retry (real non-fast-forward) | PASS | 13.3 s |
| list, verify and delete everything | PASS | 31.6 s |
| cleanup leaves no test items in the repository | PASS | 1.1 s |

`BUILD SUCCESSFUL in 4m 45s`; run prefix `e2e-1a2a486ea36-61d6`, repo clean
(`vault marker present: false`).

Folder scenario details: created `Music → Artist → Album`; uploaded an encrypted
`.mp3`-named binary (256 KiB chunks) and a plaintext Unicode `.mp3` into `Album` plus a
`readme.txt` into `Music`; verified folder-aware contents and counts; moved `readme.txt`
into `Album` (only the manifest changed, chunk blob SHAs identical); downloaded/reassembled
all three files into a temporary `Music/Artist/Album/...` tree and compared bytes and
SHA-256; confirmed non-recursive delete of non-empty `Album`/`Artist` is refused; deleted
`Album` recursively (1 folder + 3 items); deleted now-empty `Artist` non-recursively;
created/deleted an empty folder; recursively deleted `Music` + empty child; verified no
folder markers remained. The `concurrent writer` step injects a real commit between tree
creation and `PATCH /git/refs/heads/main`, triggering GitHub's 422 non-fast-forward, and
verifies the retry re-parents on the fresh head and preserves the concurrent file.

Cleanup: the run deletes every uploaded item/folder under its unique prefix and asserts
no leftover paths (except an optional `.hubvault` bootstrap marker) remain. Test items in
`device-test` from device verification were deleted separately (§5).

## 5. Device verification

Device: `adb -s 127.0.0.1:5555` — moto g play 2026, Android 16 (API 36), 720×1604
@ 220 dpi (rotation locked to 0 for portrait testing). Debug APK installed with
`scripts/install.sh`; `POST_NOTIFICATIONS` allowed.

> The test device is shared with other sessions; the harness re-foregrounded HubVault
> between steps, and an independent interactive session also exercised folder upload
> (an 8-track `Metallica` folder, `.m4a` files 4.5–9.5 MB) into the test vault during
> testing. Those items were used as additional folder-upload evidence and removed during
> cleanup.

### 5.1 Vault configuration and first encrypted file flow (pre-folder build, same adapters)

- Onboarding → **Add vault**: displayed vault setup with validation; **Test connection**
  showed `Connected to CodyEdwin/hubvault-e2e · push access OK · default branch main`;
  saved `DeviceVault` (`CodyEdwin/hubvault-e2e @ main · device-test`). Token stored in
  Android Keystore-wrapped prefs (never in SQLite or logs).
- SAF multi-chunk upload of a 2,626,440-byte random binary with 1 MiB chunks and AES-256-GCM
  enabled: upload options dialog showed chunk size, encryption explanation and passphrase;
  transfer completed with 3 chunks; manifest SHA-256 matched the source
  (`f2446acb…0f10`).
- **Verify** on device re-downloaded and decrypted 3 chunks: “All 3 chunks and the
  whole-file SHA-256 verified” with the same SHA-256.
- **Download** via `ACTION_CREATE_DOCUMENT` to `Download/hubvault-device-restored.bin`;
  success dialog offered Open/Share/Done; pulled file matched the source byte-for-byte
  (`sha256sum` and `cmp` OK).
- Second encrypted upload of a 2,400,000-byte file into the library via the persistent
  action row succeeded (two consecutive uploads, retest of finding f1; see §5.2).
- Delete removed the manifest and chunks atomically; `gh api` tree confirmed the paths
  were gone; cache updated.

### 5.2 Second-upload blocker (finding f1) — root cause, fix, re-verification

- **Reproduction:** with the library empty the onboarding/empty state showed
  “Upload files”; after the first upload the empty state was hidden and the Library had no
  other upload action, so a second file could not be queued (confirmed by UI dump: only the
  item row + navigation, no upload control).
- **Root cause:** the Upload action existed only inside `library_empty`
  (`btn_empty_action`) and was swapped out whenever the list had items.
- **Fix:** persistent library action row (`New folder`, `Upload files`, `Upload folder`)
  visible whenever a vault is active, independent of empty/list state; regression test
  `LibraryUiModelTest.uploadButtonStaysVisibleAfterTheLibraryBecomesNonEmpty`.
- **Device re-verification (fixed build):** uploaded file A (`hubvault-device-test.bin`,
  2.5 MB, encrypted) to completion, returned to Library, uploaded file B
  (`hubvault-device-test-b.bin`, 2.3 MB, encrypted) via the persistent **Upload files**
  button; both transfers completed (`0 active · 3 completed` etc.), both appeared in the
  Library (`2 files · 4.8 MB stored · 2 encrypted`) and both manifest/chunk trees existed in
  GitHub (`gh api` tree listed both file directories). The same persistent actions were then
  used for multi-file and folder uploads below.

### 5.3 Folder device verification (folder build)

1. **Create nested folders via UI:** root → **New folder** `Music` → open → **New folder**
   `Artist` → open → **New folder** `Album`. Breadcrumb showed
   `Root / Music / Artist / Album`; `gh api` folder markers confirmed `Music` (parent null),
   `Artist` (parent Music), `Album` (parent Artist) with `hubvault-folder/1` JSON.
2. **Multiple files into a folder:** in `Album`, **Upload files** → SAF picker multi-select
   (long-press first + tap second; DocumentsUI showed `2 selected`) for
   `hubvault-upload-a.mp3` (1,300,000 bytes) and `hubvault-upload-b.mp3` (400,000 bytes).
   The options dialog showed `2 files · 1.6 MB total` and `Destination: Music/Artist/Album`;
   plaintext upload queued both transfers; both completed; Library inside `Album` listed
   both files, and `gh api` manifests carried `folderId` = Album id.
3. **Whole folder tree upload:** at root, **Upload folder** →
   `ACTION_OPEN_DOCUMENT_TREE` → device `Download/DeviceMusic` containing
   `Artist/Album/track-one.mp3` (1,600,000 bytes), `Artist/Album/track-two.mp3`
   (700,000 bytes), `Artist/notes.txt` (5,000 bytes) and an empty `Playlists` folder.
   After the system “Allow HubVault to access folder?” confirmation, the options dialog
   showed `Folder "DeviceMusic" · 3 files · 4 folders` / `Destination: Root`. Import created
   `DeviceMusic`, `DeviceMusic/Artist`, `DeviceMusic/Artist/Album`,
   `DeviceMusic/Playlists` (empty) and queued 3 uploads sequentially; Transfers showed the
   folder path labels (`DeviceMusic/Artist/Album`, `DeviceMusic/Artist`) and all completed.
   `gh api` confirmed the recreated hierarchy and each file's `folderId`.
4. **Browse/navigate:** library root listed folders first (`DeviceMusic`, `Metallica`,
   `Music`) with counts; opening `DeviceMusic → Artist → Album` updated the breadcrumb
   (`Root / DeviceMusic / Artist / Album`) and showed the album's two tracks with audio
   icons; `Playlists` appeared as an empty folder; Up/jump dialog returned to root.
5. **Download folder with verification:** root → `DeviceMusic` folder menu →
   **Download folder** → destination tree `Download/DeviceRestore` → system Allow. Export
   refreshed the listing, recreated `DeviceRestore/DeviceMusic/Artist/Album`,
   `DeviceRestore/DeviceMusic/Artist`, `DeviceRestore/DeviceMusic/Playlists` (empty) and
   queued 3 downloads with folder labels; all completed (`0 active · 16 completed`).
   Pulled files compared to the host originals:
   - `DeviceMusic/Artist/Album/track-one.mp3` —
     `9b1ed32fc1a6f669812482b8a05826185b534c0fb875de67b17f5dffae49bea2` (match, `cmp` OK)
   - `DeviceMusic/Artist/Album/track-two.mp3` —
     `8f004c7c981d7c76221e6cfc8edba39af80a8ddb84e8cce31d177cbbd26da638` (match, `cmp` OK)
   - `DeviceMusic/Artist/notes.txt` —
     `537c24c38ff53b44fd262d3fc15b6779011d3709b01d88a75618bafb6f97af05` (match, `cmp` OK)
6. **Delete folders:** `DeviceMusic` folder menu → **Delete folder** confirm showed
   `removes 3 subfolder(s) and 3 file(s)` (recursive); after confirmation stats/list updated.
   `Music` recursive delete removed `2 subfolder(s) and 2 file(s)`; `Metallica` (8 files)
   was also deleted during cleanup. Library became empty; `gh api` tree showed **no blobs
   under `device-test/`** (no manifests, chunks or folder markers left).
7. **Remove token:** Settings → Access tokens → **Clear active vault token** → confirm.
   `run-as com.codyedwin.hubvault cat shared_prefs/hubvault_secrets.xml` showed an empty
   `<map />`; `grep -F "$(gh auth token)"` over `adb logcat -d` found no token. The app
   shows `0 saved · encrypted with Android Keystore`. `hubvault-e2e` remains private.
   No token or passphrase appears in logcat or app data.

### 5.4 Screenshots (`docs/screenshots/`)

Captured on the device (720×1604):

| File | Shows |
|---|---|
| `onboarding.png` | first-run onboarding (“Your GitHub, your vault”) |
| `vault-setup.png` | add-vault form filled with Test connection success (masked token) |
| `library.png` | library root with vault card, breadcrumb, actions, folders first |
| `folder-browsing.png` | `Root / DeviceMusic / Artist / Album` with tracks and audio icons |
| `item-detail.png` | item metadata (plaintext + stored size, chunks, SHA-256, encryption, repo path) and actions |
| `upload-options.png` | multi-file upload options showing `Destination: Music/Artist/Album`, chunk size, encryption/passphrase |
| `folder-upload-options.png` | folder upload options: `Folder "DeviceMusic" · 3 files · 4 folders`, `Destination: Root` |
| `transfers.png` | Transfers history with folder path labels on queued/completed uploads |
| `folder-download-transfers.png` | Transfers showing verified folder downloads with folder labels |
| `download-success.png` | “Download complete” dialog with verified SHA-256 and Open/Share/Done |
| `verify-success.png` | Verify result dialog (all chunks + whole-file SHA-256 verified) |
| `passphrase-prompt.png` | encrypted-file passphrase prompt with remember option |
| `settings.png` | Settings with chunk size (4 MiB recommendation), remembered passphrase, token pointer, cache actions, about + music guidance |

## 6. Known gaps / deferred items

- Lint triage above (template `NewApi` theme attributes, intentional synchronous secret
  writes, unused template drawables); no functional errors.
- Folder navigation state (`currentFolderId`) resets to root on activity recreation;
  SAF picker destination state is saved across rotation.
- Folder download uses one passphrase for all encrypted files in the folder; mismatched
  files fail individually and can be retried per transfer. Paused downloads restart from
  zero. See `docs/ROADMAP.md` for the full deferred list.
