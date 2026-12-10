# Morphe Download Helper integration for Desktop

The downloader uses resolvers from the MIT-licensed [Morphe Download Helper](https://github.com/GeneralZyonix/morphe-download-helper). The original copyright and [MIT license](https://github.com/GeneralZyonix/morphe-download-helper/blob/main/LICENSE) apply to the vendored Java code.

## Resolution sources

1. Original Morphe link, using the provider's resolver where supported, followed by download actions found on the page.
2. APKPure version history API.
3. APKMirror release and variant tables.
4. Uptodown version history and per-file metadata.
5. F-Droid package API.
6. Aptoide version and upload metadata, restricted to TRUSTED uploads.
7. APKPure direct APK and XAPK endpoints.
8. The upstream official-apps registry, fetched at runtime with its host allowlist.
9. GitHub Releases.

APKCube is skipped. The version button's context menu continues to open the original Morphe link.

## Architecture selection and validation

The desktop selector ranks the known Morphe ARM64 build code first within a provider. Provider metadata distinguishes variants that share a build code. APKPure exposes `native_code`, APKMirror exposes ABI columns, and Aptoide exposes supported CPUs. Uptodown and F-Droid use available ABI and build metadata. Asset names, direct links, and response headers provide hints for sources with less information.

Known ARM64 candidates and candidates with insufficient metadata are tried in provider order. Universal candidates are held for a second pass. Any verified, architecture-independent APK can be used once earlier universal options are accounted for. Known v7a candidates are deferred as links to the last pass. If an opaque link yields a verified v7a file, it can be reused in that pass. URL tracking avoids duplicate transfers within the request. Files with missing architecture hints can require a full transfer for validation. Once a universal archive is verified, opaque transfers are skipped while metadata-confirmed ARM64 candidates remain eligible.

Archive detection uses the upstream `ArchiveTypeDetector`. Final validation checks the base manifest for the exact package, version, and any allowed build codes. It reads native-library entries in the APK or in every APK member of an XAPK, APKS, or APKM install set. Required split dependencies and inconsistent or malformed members are rejected. Embedded APKs are inspected one at a time with archive, entry count, and size limits. ZIP directories with x86-only libraries are rejected. A split archive containing multiple independent base APKs is ambiguous and rejected. Uptodown retains its SHA-256 verification.

The cache revalidates existing files and uses architecture-specific filenames for new downloads. Verified ARM64 files can be reused immediately. Verified universal and architecture-independent files participate in the priority order. Cached v7a files are retained as last-resort fallbacks.

A web challenge can require opening the original link manually. Publisher-certificate verification is outside the current validation.

## Syncing upstream

The upstream revision and vendored file list are recorded in `.github/upstream/morphe-download-helper.json`. `HelperFacade.java` and the desktop JVM utility adapters are maintained locally. The architecture metadata extensions to the vendored APKPure, APKMirror, Uptodown, F-Droid and GitHub resolvers are recorded in `.github/upstream/morphe-download-helper.patch`.

Run `python3 .github/scripts/sync_morphe_download_helper.py` from the repository root, or trigger **Check Morphe Download Helper upstream** in GitHub Actions. The script stages and adapts upstream sources in a temporary directory, then applies the desktop patch before copying the files back. If a patch hunk fails, update the patch against the new upstream sources and review the resolver changes before rerunning the sync. The scheduled workflow opens a reviewable PR when upstream changes. The PR build compiles and tests the source.

## Build

GitHub Actions runs `./gradlew test shadowJar --no-daemon` on push and pull requests and uploads the executable JAR as a workflow artifact.

Runtime logs and UI status show the preferred build, provider, discovered and verified architectures, rejection reasons, and fallback decisions. You can override APKMirror's SDK filter with `-Dmorphe.autodl.androidSdk=35`.

To build an artifact without publishing a release, include `[skip release]` in the push's head commit message. Manual release dispatch remains available.
