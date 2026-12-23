# Build template provenance

HubVault's Gradle build is adapted from the local Android project
`/home/reich/projects/reich-root-explorer` (itself the published
`CodyEdwin/reich-root-explorer` repo), which is verified on the same host,
toolchain and device.

## Copied verbatim from the template
- `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar|properties` (Gradle 8.13)
- `gradle.properties` (low-memory: daemon off, 512m heap, 1 worker)
- `scripts/build.sh` (detects JAVA_HOME, passes arm64 aapt2 override, defaults to `:app:assembleDebug`)
- `scripts/setup-env.sh` (SDK/JDK detection, writes `local.properties`)
- `.gitignore`
- `LICENSE` (MIT, Copyright 2026 Cody Edwin)
- `app/src/main/res/drawable/*` (79 XML shapes/vectors = the template design system)
- `app/src/main/res/mipmap-anydpi-v26/*` (adaptive launcher icons)
- `app/src/main/res/values/colors.xml`, `dimens.xml` (design tokens)
- `app/src/main/res/values/themes.xml`, `values-v31/themes.xml` (renamed `Theme.Reich` → `Theme.HubVault`)

## Adapted from the template
- Root `build.gradle`: same AGP 8.6.1 plugin; adds subproject test config and VERSION read.
- `settings.gradle`: two modules (`:core` pure-Java library, `:app` Android) instead of one;
  repositories identical (google + mavenCentral, FAIL_ON_PROJECT_REPOS).
- `app/build.gradle`: same compileSdk 34 / buildTools 35.0.1 / minSdk 26 / targetSdk 34 /
  Java 17 / signing conventions / dependency set; adds `implementation project(':core')`,
  `testOptions`, versionName/versionCode; release falls back to debug signing when no
  `keystore.properties` is present (same intent as the template).
- `scripts/install.sh`: package id changed to `com.codyedwin.hubvault`, serial selectable.
- `core/build.gradle`: new `java-library` module (JUnit 4.13.2, org.json, pure-Java OkHttp 3.14.9).

## Rules carried over
Java only, Groovy DSL only, no Kotlin/Compose, no Material dependency (custom XML design
system), no hardcoded SDK/aapt2 paths in committed Gradle files, no secrets committed.
