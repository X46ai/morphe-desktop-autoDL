# AutoMorphe settings

Close the desktop app before editing its saved settings. Replace AutoMorphe.jar with your JAR filename.
Use `java -jar AutoMorphe.jar settings list` for this list and `java -jar AutoMorphe.jar settings get NAME` to read a setting.
CSV replaces the enabled list in priority order. Omitted entries are disabled. Keep at least one entry.
Use stdin for a hidden prompt or pipe one line. The clear option removes the stored value. Reading secrets only reports their status.
Quote paths with spaces. Use default to restore the default path. For target-sdk, 0 selects automatic detection.

| Example | Accepted values |
| --- | --- |
| `java -jar AutoMorphe.jar settings set download-on-left-click on` | on off |
| `java -jar AutoMorphe.jar settings set show-unpatched on` | on off |
| `java -jar AutoMorphe.jar settings set reuse-downloads on` | on off |
| `java -jar AutoMorphe.jar settings set prerelease-fallback on` | on off |
| `java -jar AutoMorphe.jar settings set prune-originals on` | on off |
| `java -jar AutoMorphe.jar settings set download-all on` | on off |
| `java -jar AutoMorphe.jar settings set continue-after-failure on` | on off |
| `java -jar AutoMorphe.jar settings set target-sdk 0` | 0 26 27 28 29 30 31 32 33 34 35 36 37 |
| `java -jar AutoMorphe.jar settings set read-timeout-seconds 15` | 15 30 45 60 90 120 180 |
| `java -jar AutoMorphe.jar settings set batch-delay-seconds 0` | 0 1 2 5 10 15 30 60 |
| `java -jar AutoMorphe.jar settings set patch-channel stable` | stable prerelease stable-then-prerelease |
| `java -jar AutoMorphe.jar settings set batch-channel stable` | stable prerelease stable-then-prerelease |
| `java -jar AutoMorphe.jar settings set download-sources original,apkpure,apkmirror` | CSV original apkpure apkmirror uptodown fdroid aptoide official github |
| `java -jar AutoMorphe.jar settings set download-variants arm64-v8a,universal,independent` | CSV arm64-v8a universal independent armeabi-v7a x86_64 x86 |
| `java -jar AutoMorphe.jar settings set enable-parallax on` | on off |
| `java -jar AutoMorphe.jar settings set use-sharp-corners on` | on off |
| `java -jar AutoMorphe.jar settings set use-outlines on` | on off |
| `java -jar AutoMorphe.jar settings set show-app-icons on` | on off |
| `java -jar AutoMorphe.jar settings set show-more-apps-card on` | on off |
| `java -jar AutoMorphe.jar settings set auto-cleanup-temp-files on` | on off |
| `java -jar AutoMorphe.jar settings set auto-start-adb on` | on off |
| `java -jar AutoMorphe.jar settings set auto-install-after-patching on` | on off |
| `java -jar AutoMorphe.jar settings set auto-route-links-after-install on` | on off |
| `java -jar AutoMorphe.jar settings set disable-stock-links-after-install on` | on off |
| `java -jar AutoMorphe.jar settings set developer-options on` | on off |
| `java -jar AutoMorphe.jar settings set validate-fingerprints on` | on off |
| `java -jar AutoMorphe.jar settings set verify-with-sdk on` | on off |
| `java -jar AutoMorphe.jar settings set theme dark` | dark light amoled system |
| `java -jar AutoMorphe.jar settings set color-style morphe` | morphe monochrome |
| `java -jar AutoMorphe.jar settings set background none` | none circles rings mesh space shapes snow grid particles lava matrix |
| `java -jar AutoMorphe.jar settings set output-folder default` | path / default |
| `java -jar AutoMorphe.jar settings set sdk-path default` | path / default |
| `java -jar AutoMorphe.jar settings set keystore default` | path / default |
| `java -jar AutoMorphe.jar settings set language nl-NL` | system / language tag |
| `java -jar AutoMorphe.jar settings set accent 3366FF` | RRGGBB / default |
| `java -jar AutoMorphe.jar settings set card-fill 3366FF` | RRGGBB / default / accent / MorpheFill JSON |
| `java -jar AutoMorphe.jar settings set update-channel stable` | stable dev off |
| `java -jar AutoMorphe.jar settings set keep-originals move` | move copy off |
| `java -jar AutoMorphe.jar settings set expert-mode on` | on off |
| `java -jar AutoMorphe.jar settings set keep-arm64-v8a on` | on off |
| `java -jar AutoMorphe.jar settings set keep-armeabi-v7a on` | on off |
| `java -jar AutoMorphe.jar settings set keep-x86_64 on` | on off |
| `java -jar AutoMorphe.jar settings set keep-x86 on` | on off |
| `java -jar AutoMorphe.jar settings set key-alias mykey` | alias |
| `java -jar AutoMorphe.jar settings set keystore-password stdin` | stdin / clear |
| `java -jar AutoMorphe.jar settings set key-password stdin` | stdin / clear |
| `java -jar AutoMorphe.jar settings set github-token stdin` | stdin / clear |
| `java -jar AutoMorphe.jar settings set gitlab-token stdin` | stdin / clear |
