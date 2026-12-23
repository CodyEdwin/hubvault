# HubVault — build request (authoritative product, verification and release spec)

This file is part of the lifecycle goal for `/home/reich/projects/hubvault`
(`CodyEdwin/hubvault`). Satisfy every item. Work **only** inside this repository.

## Fixed build template (from `reich-root-explorer`, do not change toolchain)

- Gradle 8.13 wrapper, AGP 8.6.1, **Groovy DSL only** (`build.gradle`/`settings.gradle`, no `.kts`),
  Java 17 source level, compileSdk 34, buildTools 35.0.1, minSdk 26, targetSdk 34, arm64-v8a.
- **Java only**: no Kotlin sources, no Kotlin Gradle plugins, no Compose, no annotation processors
  (no Room/Hilt). `org.json` and pure-Java OkHttp 3.14.9 are allowed in `:core`; a `kotlin-bom`
  platform line exists purely to align transitive AndroidX stdlib versions.
- Keep the custom XML design system (colors/dimens/themes/drawables copied from the template) and
  AppCompat / RecyclerView / SwipeRefreshLayout / ViewPager / Core deps. No Material dependency needed.
- Keep `scripts/build.sh`, `scripts/setup-env.sh`, `scripts/install.sh`, low-memory `gradle.properties`.
- `:core` is a pure-JVM `java-library` (no `android.*` imports). `:app` is the Android module and
  depends on `:core`. Never hardcode SDK/aapt2 paths in committed Gradle files; never commit
  `local.properties`, tokens, keystores or passphrases. Read `AGENTS.md` and `docs/TEMPLATE.md`.

## Architecture — as modular as possible

- `:core` packages (small classes, interfaces, no god-classes):
  - `chunk` — planner, streaming chunk reader/source abstraction, hashing.
  - `manifest` — `VaultManifest` v1 model + JSON codec + strict validation.
  - `crypto` — PBKDF2-HMAC-SHA256 key derivation, AES-256-GCM chunk cipher, secure random, key material.
  - `layout` — repo path scheme, `FileId` (UUID), validation, path-safety (never trust manifest strings).
  - `github` — `GitHubClient` interface, `GitHubRestClient` (OkHttp), URL builder, DTOs, typed error
    hierarchy (auth, not-found, rate-limit, conflict, server, network), retry/backoff policy,
    plus an in-memory fake / local HTTP fake for tests.
  - `vault` — `VaultService` (put/get/list/delete/verify) over small interfaces, resumable upload
    state, download/reassembly/verification, integrity verifier.
- `:app` — thin shell over `:core`: interfaces/adapters for SAF source and destination, Android
  Keystore-encrypted token store, SQLite persistence via `SQLiteOpenHelper` (no Room),
  application-scoped `TransferCoordinator`, foreground `TransferService` (`dataSync`) +
  notifications, screens/adapters/view models in Java. Never put protocol/crypto logic in Activities.
- `:core` JUnit 4 suite is the main test surface. Optional headless E2E JUnit is gated by env vars
  `HUBVAULT_E2E_TOKEN`, `HUBVAULT_E2E_REPO`, `HUBVAULT_E2E_BRANCH` and run by `scripts/e2e.sh`.

## Required behavior (document the exact wire format in `docs/PROTOCOL.md`)

1. **Vaults**: saved connections `{label, owner, repo, branch (default main), prefix (default
   "hubvault")}`; add/edit/delete/switch active; validate via GitHub API (`GET /repos/{owner}/{repo}`
   + push permission); masked PAT field stored encrypted with an Android Keystore key, clear-token
   action; actionable errors for 401/403/404/rate-limit/network. Optional "create private
   repository" helper when the repo is missing. Support empty repositories (bootstrap initial
   ref/commit).
2. **Chunked upload**: SAF `ACTION_OPEN_DOCUMENT` (multiple, persistable permission). Chunk size
   configurable, default 1 MiB (options 256 KiB, 512 KiB, 1 MiB, 2 MiB, 4 MiB), recorded per file.
   `fileId` = random UUID. Repo layout `<prefix>/files/<fileId>/manifest.json` +
   `<prefix>/files/<fileId>/chunks/000000.bin` (6-digit zero-padded, lower index first).
   Manifest v1 JSON: `format` `"hubvault/1"`, `id`, `name`, `mime`, `size`, `sha256`, `chunkSize`,
   `chunkCount`, `createdAt`, `chunks[{index,size,sha256,blob}]`, `encryption` (`null` or
   `{alg:"AES-256-GCM", kdf:"PBKDF2WithHmacSHA256", iterations:210000, salt:b64(16B),
   noncePrefix:b64(8B), tagBits:128}`). Use the Git Data API: upload chunks as blobs (base64,
   bounded concurrency 2–4), then one atomic `tree(base_tree) -> commit -> PATCH ref` with chunks +
   manifest (manifest last so partial uploads never list); handle non-fast-forward ref updates
   (409/422) by re-parenting on the fresh head with bounded retries; retry 403/429/5xx honouring
   `Retry-After` and `X-RateLimit-Reset`; never create one commit per chunk on the happy path.
3. **Encryption** (default ON when a vault passphrase is set; per-upload toggle): AES-256-GCM per
   chunk, key = PBKDF2WithHmacSHA256(passphrase, per-file random 16B salt, 210000 iterations), IV =
   noncePrefix (8 random bytes) || uint32BE(chunk index), AAD binds fileId + index; ciphertext +
   16B tag stored; passphrase never logged or uploaded. Wrong/missing passphrase or tampered data
   must fail with a clear GCM/integrity error. Passphrase entry + optional "remember"
   (Keystore-wrapped) + explanation; handle empty files and Unicode names.
4. **Library home**: active vault selector + stats, search/sort, pull-to-refresh, rows with type
   icon, name, size, chunk count, date, lock marker; onboarding/empty state; offline cache in
   SQLite. Item detail: name, fileId, plaintext + stored size, chunk size/count, SHA-256, created,
   repo path, encryption info; actions Download, Verify, Copy path, Delete (atomic commit removing
   manifest + chunks via tree `sha:null` entries; confirm; update cache).
5. **Download & restore**: SAF `ACTION_CREATE_DOCUMENT` (suggested name) or chosen destination;
   stream chunks in order (bounded prefetch, never hold the whole file in memory), verify each
   chunk sha256 + GCM tag, decrypt, write to output, verify overall plaintext SHA-256; on failure
   delete/truncate the partial output and report the exact reason; progress; on success offer
   Open/Share. Verify action re-downloads and checks everything without writing a file.
6. **Transfers**: durable SQLite transfer records (direction, vault, fileId, name, size, chunkSize,
   chunkCount, manifest JSON incl. crypto params for resumable uploads, per-chunk progress,
   status queued/running/paused/failed/completed/interrupted, bytes, error, timestamps). Upload
   queue runs in a foreground service (`dataSync`) with a progress notification (Pause/Cancel
   actions) + `TransferCoordinator`; pause/resume/cancel/retry; uploaded chunks are skipped on
   resume and ciphertext stays identical (persisted salt/noncePrefix); recover interrupted
   transfers after process death; completed history with clear action. No silent data loss;
   durable DB update per chunk.
7. **Settings**: chunk size, default encryption, passphrase management, remember toggle, token
   pointer, cache refresh, about (version, protocol `hubvault/1`).
8. **Quality/UX**: polished dark UI on the template design system for 720×1604 @ 220 dpi,
   insets/edge-to-edge handled, 44dp+ touch targets, contentDescriptions, clear loading/empty/error
   states, rotation/process-death safe, no network on the main thread, no secrets in logs. Use
   try-with-resources and a locked-down manifest (INTERNET, ACCESS_NETWORK_STATE,
   POST_NOTIFICATIONS, FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC only).

## Verification (record fresh evidence at every gate; never claim what you did not run)

- `scripts/build.sh :core:test` — full JUnit suite passes (report count); cover planner, manifest
  round-trip/validation, crypto round-trip/tamper/wrong passphrase, path safety, retry/backoff,
  fake or local-HTTP GitHub server upload/download/resume/conflict/delete.
- `scripts/build.sh` (debug APK) and `scripts/build.sh :app:assembleRelease`; lint triaged.
- **Real GitHub E2E**: create private repo `CodyEdwin/hubvault-e2e` if missing (gh CLI is
  authenticated as CodyEdwin; get the token only via `gh auth token` into an env var, never print
  or commit it), run `scripts/e2e.sh` covering multi-chunk binary round-trip (8–12 MB random),
  empty file, Unicode name, encrypted + unencrypted, simulated mid-upload failure + resume,
  wrong passphrase/tamper detection, concurrent upload conflict retry, list/verify/delete, and
  clean up test items. Leave `hubvault-e2e` private.
- **Device**: `scripts/install.sh` on adb `127.0.0.1:5555` (moto g play 2026, Android 16). Drive
  the real UI (adb/uiautomator) to add the private test vault, upload a real multi-chunk file via
  SAF, confirm the item lists and exists in the GitHub repo (`gh api`), download/restore to a
  destination and confirm SHA-256 matches the original, verify, delete; remove the test token from
  the device afterwards. Save screenshots (library, item detail, upload options, transfers, vault
  setup, download success, settings, onboarding) to `docs/screenshots/`. If one automation step is
  genuinely blocked, record the exact blocker and still prove the flow via core E2E + APK smoke,
  after a genuine best effort.

## Docs & release

- `README.md` (what/why, features, how it works, screenshots, install, build, PAT/vault setup,
  protocol summary, honest limits: repo size/rate limits, metadata not encrypted, lost passphrase
  unrecoverable, private repo recommended, don't abuse as a CDN), `docs/ARCHITECTURE.md` (modules,
  packages, data flow, threading, DB schema, error taxonomy), `docs/PROTOCOL.md`,
  `docs/VERIFICATION.md`, `CHANGELOG.md`, `AGENTS.md` (rules, commands, current state),
  `docs/ROADMAP.md` for anything deferred.
- Version `0.1.0` (versionCode 1) in `VERSION`; logical commits on `main`; push to `origin`
  (`CodyEdwin/hubvault`); tag `v0.1.0`; create GitHub release `v0.1.0` with
  `app/build/outputs/apk/release/app-release.apk` attached and changelog notes; verify the release
  via `gh`. Update project memory with key facts and follow-ups.
- No corner cutting: no weakened tests, no stubs left behind, no Kotlin anywhere, no unverified
  claims. Record deferred polish precisely in `docs/ROADMAP.md` and memory.

## Environment

Host aarch64, ~3.5 GB RAM, disk tight (~2.4 GB free) — keep Gradle builds sequential
(`gradle.properties` already tuned, daemon off), avoid unnecessary dependency downloads, clean
stale build outputs if disk gets tight. Java 21 at `/usr/lib/jvm/java-21-openjdk-arm64`, SDK at
`/root/android-sdk`, device `127.0.0.1:5555`. Other lifecycle runs may be active on the host:
never touch other projects, repos or processes.
