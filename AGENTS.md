# AGENTS.md — HubVault

Binding instructions for humans and AI agents working in `/home/reich/projects/hubvault`.

## What this is
HubVault is a **Java-only Android app** that uses a user's GitHub repository as
Drive-like file storage: files are split into chunks, optionally encrypted, committed
atomically to GitHub via the Git Data API, organised in folders, listed in a library,
downloaded, verified and reassembled byte-for-byte.
Public repo: `CodyEdwin/hubvault`. Version `0.1.0`, protocol `hubvault/1`
(folders: `hubvault-folder/1`).

## Build template (fixed — do not change toolchain)
Derived from the local `reich-root-explorer` project (see `docs/TEMPLATE.md`):
- Gradle **8.13** wrapper, Android Gradle Plugin **8.6.1**, **Groovy DSL only** (`build.gradle`, `settings.gradle`).
- Java 17 source/target; compileSdk 34, buildTools 35.0.1, minSdk 26, targetSdk 34, arm64-v8a.
- Low-memory `gradle.properties` (daemon off, 512m heap) for this aarch64 host.
- `scripts/setup-env.sh` detects SDK/JDK; `scripts/build.sh` builds and passes the arm64
  `-Pandroid.aapt2FromMavenOverride`; `scripts/install.sh` installs on adb `127.0.0.1:5555`;
  `scripts/e2e.sh` runs the env-gated real-GitHub E2E suite.
- Dependencies from the template: appcompat 1.6.1, recyclerview 1.3.2, swiperefreshlayout 1.1.0,
  viewpager 1.0.0, core 1.12.0, annotation 1.7.1, JUnit 4.13.2. `:core` uses pure-Java
  OkHttp 3.14.9 and org.json (`compileOnly` + testImplementation; provided by Android at
  runtime). Custom XML design system in `app/src/main/res` (colors, dimens, themes,
  drawables copied from the template). No Material, no documentfile/Room dependencies.

## Hard rules
1. **Java only.** No Kotlin sources, no Kotlin plugins, no Kotlin DSL (`.kts`), no Compose,
   no annotation processors (no Room/Hilt). `org.json` and OkHttp are libraries, not app code.
2. **Groovy only** for Gradle files. Keep the template's wrapper/AGP/SDK levels and scripts.
3. **Modular.** `:core` is pure JVM (no `android.*` imports) with focused packages
   (`chunk`, `manifest`, `crypto`, `layout`, `github`, `vault`); `:app` holds UI and platform
   adapters (`data`, `security`, `saf`, `transfer`, `ui`) behind interfaces. Never put
   protocol/crypto logic in Activities.
4. **No secrets in the repo or logs.** Never commit tokens, `local.properties`, keystores,
   passphrases or `keystore.properties`. Never log PATs or passphrases. TLS only.
5. **No hardcoded machine paths in committed Gradle files** (`sdk.dir`, aapt2 paths belong in
   `local.properties` / scripts only).
6. **Never trust manifest/folder JSON for paths.** IDs are UUIDs; chunk indexes are integers;
   folder/file paths are derived from validated ids, never from names or strings in downloaded
   JSON. Folder names are metadata only and reject `/`, `\`, controls.
7. **Tests are never weakened.** Core logic runs on the JVM with JUnit 4; real-GitHub E2E is
   gated by env vars (`HUBVAULT_E2E_TOKEN`, `HUBVAULT_E2E_REPO`, `HUBVAULT_E2E_BRANCH`) and
   skipped when absent. Record only evidence you actually observed.
8. **Second-upload invariant.** The Library always shows its action row (New folder /
   Upload files / Upload folder) when a vault is active — never hide the upload entry point
   behind the empty state. Covered by `LibraryUiModelTest`.

## Repository map
- `core/` — pure-JVM library + JUnit 4 tests (`src/test`), including `InMemoryGitHubClient`,
  `LocalGitHubHttpServer` and env-gated `core.e2e.RealGitHubE2ETest`.
  - `layout`: `FileId`, `RepoLayout` (files/chunks/folders paths), `VaultRef`, `PathSafety`.
  - `manifest`: `VaultManifest` v1 (optional `folderId`), `ChunkEntry`, `EncryptionSpec`,
    `ManifestCodec`.
  - `crypto`: `PassphraseDeriver` (PBKDF2 210k), `ChunkCipher` (AES-256-GCM),
    `KeyMaterial`, `KeyCheck`, `Zeroize`.
  - `chunk`: `ChunkSize`, `ChunkPlan`, `ChunkSource/Sink`, `ChunkReader`, `BoundedPrefetch`,
    `Sha256`.
  - `github`: `GitHubClient`, `GitHubRestClient`, `GitHubUrls`, `RetryPolicy`, typed
    `GitHubException` hierarchy, DTOs.
  - `vault`: `VaultService` (contents/list/upload/resume/download/verify/delete, folders,
    move item), `UploadSession`/store, `VaultFolder`, `FolderMarkerCodec`, results,
    `VaultException` hierarchy.
- `app/` — Android shell.
  - `AppGraph`, `HubVaultApp`, `MainActivity` (host, navigation, SAF flows, dialogs).
  - `data`: `VaultDatabase` (SQLite v2: vaults/items/folders/transfers),
    `VaultRepository`, `SettingsStore`, `TransferRecord`, `ErrorMessages`.
  - `security`: `KeystoreSecretStore`, `TokenStore`.
  - `saf`: `SafFiles`, `SafStreams`, `FolderTree`, `FolderUploader`, `FolderExporter`.
  - `transfer`: `TransferCoordinator`, `TransferService` (foreground `dataSync`),
    `TransferActionReceiver`.
  - `ui`: `LibraryScreen`, `ItemDetailScreen`, `VaultEditScreen`, `TransfersScreen`,
    `SettingsScreen`, `TransferAdapter`, `UploadDialog`, `LibraryUiModel`, `Format`.
- `docs/` — `PROTOCOL.md` (wire format/crypto/retries/session), `ARCHITECTURE.md`,
  `VERIFICATION.md`, `TEMPLATE.md`, `ROADMAP.md`, `BUILD-REQUEST.md` (original spec),
  `screenshots/`.
- Root: `README.md`, `CHANGELOG.md`, `VERSION` (`0.1.0`), `LICENSE` (MIT).

## Build & verify
```sh
scripts/setup-env.sh --write                   # detect SDK/JDK (writes local.properties)
scripts/build.sh :core:test                    # 85 pure-JVM unit tests (E2E skipped without env)
scripts/build.sh :app:testDebugUnitTest        # 3 app presentation-rule tests
scripts/build.sh                               # :app:assembleDebug
scripts/build.sh :app:assembleRelease          # release APK
scripts/build.sh :app:lintDebug                # lint report (triaged in docs/VERIFICATION.md)
scripts/install.sh                             # install + launch on adb 127.0.0.1:5555
scripts/e2e.sh                                 # real-GitHub E2E against private CodyEdwin/hubvault-e2e
```
Java 21 lives at `/usr/lib/jvm/java-21-openjdk-arm64`; SDK at `/root/android-sdk`
(platform android-34, build-tools 35.0.1). Run Gradle tasks sequentially (host has ~3.5 GB RAM,
no daemon). Never run two Gradle builds at once; never touch other projects/processes.
The test device (`127.0.0.1:5555`) can be shared with other sessions — bring HubVault to the
front (`adb shell am start -n com.codyedwin.hubvault/.MainActivity`), keep `user_rotation 0`
for 720x1604 screenshots, and expect occasional interference.

## Device
- `adb -s 127.0.0.1:5555` — moto g play 2026, Android 16 (API 36), 720x1604 @ 220 dpi.
- App id `com.codyedwin.hubvault`.
- Debug app data persists across `install -r`; the verification vault was left configured
  with prefix `device-test` and **no saved token** after verification.

## Protocol notes (details in docs/PROTOCOL.md)
- Manifest v1: `format`, `id`, `name`, `mime`, `size`, `sha256`, `chunkSize`, `chunkCount`,
  `createdAt`, `chunks[{index,size,sha256,blob}]`, `encryption` (null or AES-256-GCM spec),
  optional `folderId` (absent/null = root).
- Folder marker: `<prefix>/folders/<uuid>.json` `{format:"hubvault-folder/1", id, name,
  parentId (null=root), createdAt}`.
- Uploads: chunk blobs (bounded 2–4) → manifest blob → one tree(base_tree) + commit + ref
  PATCH; manifest last; conflict re-parent retry (5 attempts); delete/folder ops are single
  atomic commits of `sha:null` / marker blobs.
- Empty repos: bootstrap via Contents API `PUT <prefix>/.hubvault`; treat canonical empty
  tree SHA (`4b825dc...`) as empty without GET; keep `.hubvault` if a delete would empty the
  tree; poll ref visibility after writes.
- Encryption: AES-256-GCM per chunk, PBKDF2-HMAC-SHA256 210,000 iterations, per-file 16B
  salt, 8B noncePrefix, IV = noncePrefix‖uint32BE(index), AAD = `hubvault/1:<fileId>:<index>`,
  128-bit tag appended. Empty file = one zero-byte chunk (16-byte tag when encrypted).
- Metadata (names/sizes/hashes/folder names) is not encrypted; manifests are unsigned.

## State
- 0.1.0 implemented and verified: core unit tests, app unit tests, debug + release APKs,
  lint (triaged), real GitHub E2E (incl. folders), device verification (two consecutive
  uploads, encrypted upload/verify/download/delete, nested folders, multi-file upload into
  folder, folder upload tree, folder download with SHA-256 match, folder deletes, cleanup,
  token removal) with screenshots in `docs/screenshots/`.
- Deferred items and known limits are recorded in `docs/ROADMAP.md` and the README.
- When changing behavior, update the relevant docs, tests and screenshots, and re-run the
  affected verification commands before committing.
