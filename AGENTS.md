# AGENTS.md — HubVault

Binding instructions for humans and AI agents working in `/home/reich/projects/hubvault`.

## What this is
HubVault is a **Java-only Android app** that uses a user's GitHub repository as file storage:
files are split into small chunks, optionally encrypted, committed to GitHub via the Git Data
API, listed in a library, downloaded, verified and reassembled byte-for-byte.

## Build template (fixed)
Derived from the local `reich-root-explorer` project (see `docs/TEMPLATE.md`):
- Gradle **8.13** wrapper, Android Gradle Plugin **8.6.1**, **Groovy DSL only** (`build.gradle`, `settings.gradle`).
- Java 17 source/target; compileSdk 34, buildTools 35.0.1, minSdk 26, targetSdk 34, arm64-v8a.
- Low-memory `gradle.properties` (daemon off, 512m heap) for this aarch64 host.
- `scripts/setup-env.sh` detects SDK/JDK; `scripts/build.sh` builds and passes the arm64
  `-Pandroid.aapt2FromMavenOverride`; `scripts/install.sh` installs on adb `127.0.0.1:5555`.
- Dependencies from the template: appcompat 1.6.1, recyclerview 1.3.2, swiperefreshlayout 1.1.0,
  viewpager 1.0.0, core 1.12.0, annotation 1.7.1, JUnit 4.13.2. `:core` may use pure-Java
  OkHttp 3.14.9 and org.json. Custom XML design system in `app/src/main/res` (colors, dimens,
  themes, drawables copied from the template).

## Hard rules
1. **Java only.** No Kotlin sources, no Kotlin plugins, no Kotlin DSL (`.kts`), no Compose,
   no annotation processors (no Room/Hilt). `org.json` and OkHttp are libraries, not app code.
2. **Groovy only** for Gradle files. Keep the template's wrapper/AGP/SDK levels and scripts.
3. **Modular.** `:core` is pure JVM (no `android.*` imports) with focused packages
   (`chunk`, `manifest`, `crypto`, `layout`, `github`, `vault`); `:app` holds UI and platform
   adapters behind interfaces. Never put protocol/crypto logic in Activities.
4. **No secrets in the repo or logs.** Never commit tokens, `local.properties`, keystores,
   passphrases or `keystore.properties`. Never log PATs or passphrases. TLS only.
5. **No hardcoded machine paths in committed Gradle files** (`sdk.dir`, aapt2 paths belong in
   `local.properties` / scripts only).
6. **Never trust manifest paths.** IDs are UUIDs; chunk indexes are integers; derive repo paths
   from validated IDs, never from strings supplied by a downloaded manifest.
7. **Tests are never weakened.** Core logic runs on the JVM with JUnit; real-GitHub E2E is
   gated by env vars (`HUBVAULT_E2E_TOKEN`, `HUBVAULT_E2E_REPO`, `HUBVAULT_E2E_BRANCH`) and
   skipped when absent. Record only evidence you actually observed.

## Build & verify
```sh
scripts/setup-env.sh --write     # detect SDK/JDK (writes local.properties)
scripts/build.sh                 # :app:assembleDebug
scripts/build.sh :core:test      # pure-JVM unit tests
scripts/build.sh :app:assembleRelease
scripts/install.sh               # install + launch on adb 127.0.0.1:5555
```
Java 21 lives at `/usr/lib/jvm/java-21-openjdk-arm64`; SDK at `/root/android-sdk`
(platform android-34, build-tools 35.0.1). Run Gradle tasks sequentially (host has ~3.5 GB RAM).

## Device
- `adb -s 127.0.0.1:5555` — moto g play 2026, Android 16 (API 36), 720x1604 @ 220 dpi.
- App id `com.codyedwin.hubvault`.

## State
Scaffold only (this file, build files, placeholder `MainActivity`, copy of template design
tokens). Protocol, core, app, tests and docs are built by the lifecycle run. Keep this file
and `docs/` updated as the truth changes.
