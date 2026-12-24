#!/usr/bin/env python3
"""Refresh the JVM-compatible MIT helper resolvers from the latest stable GitHub release.

Package declarations and Android utility calls are adapted. See
docs/DOWNLOAD_HELPER_INTEGRATION.md.
"""
import json
import os
import subprocess
from tempfile import TemporaryDirectory
from pathlib import Path
from urllib.parse import quote
from urllib.request import Request, urlopen

OWNER = "GeneralZyonix"
REPO = "morphe-download-helper"
SOURCES = (
    "ApkPureAssets.java",
    "ApkPureSource.java",
    "ApkMirrorSearch.java",
    "ApkMirrorSource.java",
    "FdroidSource.java",
    "ArchiveTypeDetector.java",
    "SplitSearchPlan.java",
    "UptodownApi.java",
    "GitHubReleaseResolver.java",
    "ReleaseRepo.java",
)
BASE = "app/src/main/java/be/alterra/morphehelper/"
DEST = Path("src/main/java/app/morphe/engine/downloadhelper")
META = Path(".github/upstream/morphe-download-helper.json")
DESKTOP_PATCH = META.with_suffix(".patch")

def get(url: str) -> bytes:
    headers = {"User-Agent": "MorpheDesktop-autoDL-source-sync/1.0"}
    token = os.environ.get("GITHUB_TOKEN")
    if token and url.startswith("https://api.github.com/"):
        headers["Authorization"] = f"Bearer {token}"
    request = Request(url, headers=headers)
    with urlopen(request, timeout=30) as response:
        return response.read()

def main():
    api = f"https://api.github.com/repos/{OWNER}/{REPO}"
    release = json.loads(get(f"{api}/releases/latest"))
    if release["draft"] or release["prerelease"]:
        raise RuntimeError("Expected a published stable release")
    tag = quote(release["tag_name"], safe="")
    data = json.loads(get(f"{api}/commits/refs/tags/{tag}"))
    print(f"Checking stable release {tag}")
    commit = data["sha"]
    # A manually tested release candidate may be ahead of the stable channel.
    if META.exists():
        current = json.loads(META.read_text(encoding="utf-8"))["commit"]
        if current != commit:
            comparison = json.loads(get(f"{api}/compare/{current}...{commit}"))
            if comparison["status"] == "behind":
                print(f"Skipping older stable release {tag} to avoid a downgrade")
                if os.environ.get("GITHUB_STEP_SUMMARY"):
                    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
                        print(f"Stable {tag} is older than the bundled helper. Skipped.", file=summary)
                return
    changed = []
    with TemporaryDirectory(prefix="morphe-helper-sync-") as directory:
        stage = Path(directory)
        staged = stage / DEST
        staged.mkdir(parents=True)
        for name in SOURCES:
            url = f"https://raw.githubusercontent.com/{OWNER}/{REPO}/{commit}/{BASE}{name}"
            code = get(url).decode("utf-8")
            original = "package be.alterra.morphehelper;"
            if original not in code:
                raise RuntimeError(f"Upstream package changed in {name}, review required")
            code = code.replace(original, "package app.morphe.engine.downloadhelper;", 1)
            code = code.replace("import android.text.TextUtils;\n", "")
            code = code.replace("import android.util.Base64;", "import java.util.Base64;")
            code = code.replace("Base64.decode(parts[1],\n                    Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING)", "Base64.getUrlDecoder().decode(parts[1])")
            code = code.replace('TextUtils.join(", ", repos)', 'String.join(", ", repos)')
            code = (
                f"// MIT licensed upstream source: https://github.com/{OWNER}/{REPO}/blob/main/{BASE}{name}\n"
                "// Adapted for JVM/Desktop (package, Android utility adapters).\n"
                + code
            )
            (staged / name).write_text(code, encoding="utf-8")
        # Apply the desktop extensions before replacing any checked-in source.
        subprocess.run(["git", "apply", str(DESKTOP_PATCH.resolve())], cwd=stage, check=True)
        DEST.mkdir(parents=True, exist_ok=True)
        for name in SOURCES:
            code = (staged / name).read_text(encoding="utf-8")
            target = DEST / name
            if not target.is_file() or target.read_text(encoding="utf-8") != code:
                target.write_text(code, encoding="utf-8")
                changed.append(name)
    META.parent.mkdir(parents=True, exist_ok=True)
    manifest = {"upstream": f"{OWNER}/{REPO}", "commit": commit, "release": release["tag_name"],
                "files": list(SOURCES), "license": "MIT"}
    META.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"Upstream commit: {commit}; updated: {', '.join(changed) or '(none)'}")

if __name__ == "__main__":
    main()
