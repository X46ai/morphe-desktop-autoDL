# Morphe Download Helper integration for Desktop

The downloader is built around the existing MIT-licensed [Morphe Download Helper](https://github.com/GeneralZyonix/morphe-download-helper) source resolvers, rather than a single guessed APK URL. Original source copyright and the terms of [the upstream MIT license](https://github.com/GeneralZyonix/morphe-download-helper/blob/main/LICENSE) apply to the vendored Java code.

## Resolution sources

1. Upstream `docs/data/official-apps.json` is read at runtime. The host allowlist and current-version metadata are applied before downloading. Data changes upstream become available **without rebuilding** the JAR.
2. APKPure version history API (`ApkPureSource`, `ApkPureAssets`), including selecting XAPK where standalone APK is unavailable.
3. F-Droid public package API (`FdroidSource`).
4. Aptoide trusted-only API selection, matching the corresponding helper implementation.
5. APKMirror search, exact version, variant and key-page resolution (`ApkMirrorSource` and `ApkMirrorSearch`).
6. APKPure direct APK/XAPK endpoint as a last resort.

All files are checked against Morphe's expected package name, version and supported version codes **after downloading**. Archive format is detected by the upstream `ArchiveTypeDetector`. When the normal APK inspector cannot read a split archive, the embedded base APK manifest is checked. No unsupported archive is renamed to make it look like a standalone APK. Cached files are revalidated before reuse. Signer verification against publisher certificates is not yet provided; third-party sources are used at the user's discretion.

Sources needing an interactive CAPTCHA/Cloudflare challenge may not support unattended downloading; the existing manual version link remains available.

## Syncing upstream

The following source files are vendored with only a JVM package rename and removal of Android `TextUtils` imports:

```
ApkPureAssets.java
ApkPureSource.java
ApkMirrorSearch.java
ApkMirrorSource.java
FdroidSource.java
ArchiveTypeDetector.java
SplitSearchPlan.java
```

The JVM-specific `HelperFacade.java`, `TextUtils.java`, `HelperLog.java`, and `R.java` adapters are local and are intentionally **not** overwritten during upstream refresh.

Run `python3 .github/scripts/sync_morphe_download_helper.py` from the repository root, or trigger **Check Morphe Download Helper upstream** in GitHub Actions. A weekly scheduled workflow creates a reviewable PR when the upstream files change (subject to repository Actions permissions). The PR build compiles and tests the source; it is **never merged automatically**.

The recorded upstream revision is stored in `.github/upstream/morphe-download-helper.json`. If upstream changes the public resolver interfaces, adjust the desktop facade as part of the sync PR rather than automatically deploying broken code.

## Build

GitHub Actions runs `./gradlew test shadowJar --no-daemon` on push and pull requests; the executable JAR is uploaded as a workflow artifact.

Runtime logs contain source-specific failure reasons. You can override APKMirror's SDK filter with `-Dmorphe.autodl.androidSdk=35` if you need to target another Android version.

