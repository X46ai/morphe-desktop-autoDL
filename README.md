<p align="center"><img src="docs/images/AutoMorphe-github.png" alt="AutoMorphe" width="100%"></p>

# AutoMorphe 2.8.0-b3

**Find a compatible Android APK, patch it on your computer, and keep it up to date.** AutoMorphe is an unofficial fork of [Morphe Desktop](https://github.com/MorpheApp/morphe-desktop). It adds APK discovery, verified downloads and batch updates to the desktop patcher.

[Download AutoMorphe 2.8.0-b3 (JAR)](https://github.com/X46ai/morphe-desktop-autoDL/releases/download/v2.8.0-b3/AutoMorphe-2.8.0-b3.jar) · [Latest release notes](https://github.com/X46ai/morphe-desktop-autoDL/releases/latest) · [Report a problem](https://github.com/X46ai/morphe-desktop-autoDL/issues)

## Track app and patch updates in Your apps

Open **All apps**. When updates are available, choose **View** to open the **Your apps** tab, or **Patch all** to review them in a batch. You can pin **Your apps** to open it at startup.

| Status | What it means |
| --- | --- |
| App update available | Your patch sources support a newer app version. |
| Patch update available | A patch bundle you used has a newer version, even if its release notes do not mention your app. You can reuse a compatible APK. |
| App & patch update available | Both the app and a patch bundle you used have newer versions. |
| APK missing | A local file is missing. Any available update is shown alongside this status. |

A verified, supported APK appears in **Your apps** even before you patch it. Click its row to load the local file again. AutoMorphe shows one row per package and remembers it after a restart.

For a previously patched app, open its details in **Your apps** and choose **Download update & patch** to use the newest APK on your chosen channel (stable by default) and continue to patch selection. To keep an older supported version, select it under **Source APK** and choose **Patch source APK**.

## First launch

1. Install [Java 21 or newer](https://adoptium.net/temurin/releases/?version=21). Download the executable JAR from **Assets** in the [latest AutoMorphe release](https://github.com/X46ai/morphe-desktop-autoDL/releases/latest).
2. Put the JAR in a writable folder and double-click it. The first launch needs an internet connection to set up the desktop interface.
3. In **All apps**, search for an app and click its name to expand the card. Choose a version as described below, or drag an APK you already have into the window.
4. Review the selected patches and start patching. Save the result on your computer or install it on a connected Android device using ADB.

## Left-click or right-click?

**Download APKs with a left-click** is on by default under **Settings → AutoMorphe**. Turn it off to reverse the buttons where a browser link is available. Existing mouse preferences carry over when you upgrade.

| Where to click | Left-click | Right-click |
| --- | --- | --- |
| **All apps** → version button | Download and load that version into the APK card. | Open the original download link in your browser. |
| **Your apps** → **Source APK** → version | Download, verify and select that version as the source APK. | Open the original download link in your browser. |
| **Batch patching** → **Download APK** | Download, verify and select the APK for that row. | Open the original download link in your browser. |

Right-click works when the patch source provides a link. If you download a file in your browser, drag it into AutoMorphe or select it manually. A browser download is not selected automatically.

## AutoMorphe settings

Use the ⓘ button beside a setting to see a selectable terminal command. Close the app before changing saved settings from a terminal. Browse all 48 options in the [settings command list](docs/CLI_SETTINGS.md) or run `java -jar AutoMorphe.jar settings list` using your JAR filename.

Use **Settings → AutoMorphe** to adjust the defaults above.

- **Your apps and storage** controls whether unpatched APKs appear in the list and whether AutoMorphe removes superseded originals.
- **APK downloads** lets you swap the mouse buttons on download links, reuse verified local files, select an Android API level for APKMirror and set the read timeout.
- **Download sources** lets you enable and reorder providers. Both APKPure routes share one switch. When local reuse is enabled, an eligible verified file takes priority over an online search.
- **APK variants** lets you select and rank ARM64, universal with ARM64, architecture-independent, ARM32, x86_64 and x86. AutoMorphe searches enabled providers for your first choice before trying lower-ranked variants. Disabled variants are excluded from downloads and cache reuse.
- **Update channels** are independent for **Download update & patch** and batch downloads. Choose stable only, prerelease only, or stable first with prerelease fallback. The last option tries the supported experimental version if there is no usable stable download. For apps without version restrictions, prerelease discovery requires F-Droid. Clicking a specific version always requests that version.
- **Batch patching** lets you preselect **Download all updates**, pause between downloads and choose whether patching continues after an error.

New installations start with parallax off and no background animation. **Settings → System → Keep original APKs** defaults to **Move**. After a successful patch, the original moves to the managed folder. Choose **Copy** to also keep it at its previous location. Clearing the cache leaves these originals intact. They have a separate delete action.

## Update several apps at once

1. Choose **Patch all** in the update banner. Review the queue and exclude any apps you want to leave alone.
2. Select **Download all updates** next to **Start batch**. Leave it unchecked to patch only the apps that are ready with their selected files.
3. Choose **Start batch**. AutoMorphe reuses verified files and downloads missing updates one at a time before patching.
4. Check the final summary. If a download or patch fails, the remaining apps continue. The summary identifies unsuccessful apps and explains why.

## Downloads, storage and sources

- **Version selection.** Choose a specific supported version or use **Latest Stable** when the source accepts any version. The download card shows the source, architecture and progress.
- **APK checks.** AutoMorphe checks the package, requested version, required build codes and CPU architecture. It checks split archives for missing dependencies and prefers ARM64 builds by default.
- **Local files.** Downloads go to `original-apks` in the data folder, normally `morphe-data` beside the JAR. The readable `apk-index.json` tracks analyzed files, download sources and SHA-256 checksums. Startup removes missing entries without scanning your folders.
- **Version retention.** AutoMorphe keeps the last patched source and a verified replacement while you prepare an update. After a successful patch, it can remove older managed originals.
- **Patch sources.** Use Simple mode for the recommended setup or Expert mode to choose sources and versions. Sources include GitHub, GitLab, Codeberg and local patch bundles. AutoMorphe reuses source information during the session. Refresh a source manually to check again.

### Updating AutoMorphe itself

Open **Settings → System → About** to see the installed version. **2.8.0-b3** combines the Morphe Desktop version (2.8.0) with AutoMorphe's third beta (b3). Beta numbers continue across upstream updates. A stable release drops the beta suffix.

**Upgrading from autoDL?** The old autoDL updater expects the previous filename. Download the [latest AutoMorphe JAR](https://github.com/X46ai/morphe-desktop-autoDL/releases/latest) manually once, close the old app and place the new JAR beside your existing `morphe-data` folder. Launch the new JAR to keep your settings, APK index, patch history and signing key. AutoMorphe can check for future updates.

> [!WARNING]
> **Experimental software.** APKs may come from third-party providers. Compatibility checks cannot establish that an APK is safe. Use sources you trust and verify files before installing them. Some versions may be unavailable.

This fork is independently maintained and is not officially affiliated with or endorsed by the original Morphe project or Morphe Download Helper.

Please report fork-specific issues here. For download problems, include the app, requested version, source and relevant log lines. Remove tokens and personal information first.

### Credits

- **Morphe Team** — for the original Morphe Desktop project and its underlying functionality.
- **[GeneralZyonix](https://github.com/GeneralZyonix)** — for [Morphe Download Helper](https://github.com/GeneralZyonix/morphe-download-helper) and its APK discovery and downloading approach.
- All original developers and contributors who made these projects possible.

Morphe Desktop is a command-line and a GUI application that uses [Morphe Patcher](https://github.com/MorpheApp/morphe-patcher) to patch Android apps.

Morphe Desktop's CLI is based on the prior work of [ReVanced](https://github.com/ReVanced/revanced-cli).
The GUI is developed by the Morphe team.
All modifications made by Morphe can be found in the Git history.


## Documentation
See the [Morphe Desktop guide](docs/documentation.md) for patching, ADB and CLI usage. For AutoMorphe builds, use the release link above.


## License
Morphe Patches are licensed under the [GNU General Public License v3.0](LICENSE), with additional conditions under GPLv3 Section 7:

- **Attribution (7b):** Any use of this code, including derivative works, must preserve all original notices and disclaimers.
- **Name & Branding Restrictions (7c & 7e):** Derivative works must use their own distinct branding. The **"Morphe"** name, logos, and trademarks may not be used for the branding or title of derivative works (e.g., names like *"Morphe Plus"*, *"Morphe Expanded"*, or *"Morphe UserXYZ"* are strictly prohibited).

See the [LICENSE](LICENSE) file for the full GPLv3 terms and the [NOTICE](NOTICE) file for full conditions of GPLv3 Section 7
