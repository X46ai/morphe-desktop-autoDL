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

When the patch accepts any version, the latest-stable button resolves Morphe's original link before consulting other sources. Provider release metadata and the APK manifest supply the version. A Google search link triggers direct package lookups with the download providers. If no stable release can be verified, the downloader can use the version explicitly recommended by F-Droid and reports when it is a prerelease. Cached builds are keyed by their verified version, and a latest request checks provider metadata again.

## Architecture selection and validation

The desktop selector ranks the known Morphe ARM64 build code first within a provider. Provider metadata distinguishes variants that share a build code. APKPure exposes `native_code`, APKMirror exposes ABI columns, and Aptoide exposes supported CPUs. Uptodown and F-Droid use available ABI and build metadata. Asset names, direct links, and response headers provide hints for sources with less information.

Within each provider, a known ARM64-only candidate is preferred to a universal candidate. Once an archive is verified to support ARM64, it is selected and provider discovery ends. A verified architecture-independent APK can also be used. Known v7a candidates are deferred as links to the last pass. If an opaque link yields a verified v7a file, it can be reused in that pass. URL tracking avoids duplicate transfers within the request. Files with missing architecture hints can require a full transfer for validation.

Archive detection uses the upstream `ArchiveTypeDetector`. Final validation checks the base manifest for the exact package, version, and any allowed build codes. It reads native-library entries in the APK or in every APK member of an XAPK, APKS, or APKM install set. Required split dependencies and inconsistent or malformed members are rejected. Embedded APKs are inspected one at a time with archive, entry count, and size limits. ZIP directories with x86-only libraries are rejected. A split archive containing multiple independent base APKs is ambiguous and rejected. Uptodown retains its SHA-256 verification.

The cache revalidates existing files and uses architecture-specific filenames for new downloads. Verified ARM64, universal and architecture-independent files can be reused immediately. Cached v7a files are retained as last-resort fallbacks.

A web challenge can require opening the original link manually. Publisher-certificate verification is outside the current validation.

## Syncing upstream

The upstream revision and vendored file list are recorded in `.github/upstream/morphe-download-helper.json`. `HelperFacade.java` and the desktop JVM utility adapters are maintained locally. The architecture metadata extensions to the vendored APKPure, APKMirror, Uptodown, F-Droid and GitHub resolvers are recorded in `.github/upstream/morphe-download-helper.patch`.

Run `python3 .github/scripts/sync_morphe_download_helper.py` from the repository root, or trigger **Check Morphe Download Helper upstream** in GitHub Actions. The script stages and adapts upstream sources in a temporary directory, then applies the desktop patch before copying the files back. If a patch hunk fails, update the patch against the new upstream sources and review the resolver changes before rerunning the sync. The scheduled workflow opens a reviewable PR when upstream changes. The PR build compiles and tests the source.

## Build

GitHub Actions runs `./gradlew test shadowJar --no-daemon` on push and pull requests and uploads the executable JAR as a workflow artifact.

Runtime logs and UI status show the preferred build, provider, discovered and verified architectures, rejection reasons, and fallback decisions. You can override APKMirror's SDK filter with `-Dmorphe.autodl.androidSdk=35`.

To build an artifact without publishing a release, include `[skip release]` in the push's head commit message. Manual release dispatch remains available.
