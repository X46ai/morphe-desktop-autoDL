#!/usr/bin/env bash
# Publish the tested AutoMorphe JAR. Keep an identical legacy asset for alpha updaters.
set -euo pipefail

if [[ $# != 4 ]]; then
    echo "Usage: $0 <version tag> <commit SHA> <executable JAR> <release notes file>" >&2
    exit 2
fi
tag=$1
commit=$2
jar=$3
notes=$4
[[ $commit =~ ^[0-9a-f]{40}$ ]]
[[ $tag =~ ^v([0-9]+\.[0-9]+\.[0-9]+)(-b([1-9][0-9]*))?$ ]]
upstream=${BASH_REMATCH[1]}
beta=${BASH_REMATCH[3]:-}
version=${tag#v}
props=$(unzip -p "$jar" app/morphe/cli/version.properties | tr -d '\r')
for property in "version=$version" "autoDLVersion=$version" "upstreamVersion=$upstream"; do
    grep -Fxq "$property" <<< "$props" || { echo "JAR does not contain $property" >&2; exit 1; }
done
manifest=$(unzip -p "$jar" META-INF/MANIFEST.MF | tr -d '\r')
grep -Fxq "Implementation-Version: $version" <<< "$manifest"

flags=(--latest)
if [[ -n $beta ]]; then
    # Count across upstream versions. Ignore drafts and historical upstream dev tags.
    tags=$(gh api --paginate 'repos/{owner}/{repo}/releases?per_page=100' --jq '.[] | select(.draft == false) | .tag_name')
    last=$(sed -nE 's/^v[0-9]+\.[0-9]+\.[0-9]+-b([1-9][0-9]*)$/\1/p' <<< "$tags" | sort -n | tail -1)
    expected=$((${last:-0} + 1))
    [[ $beta == "$expected" ]] || { echo "Expected beta b$expected, got b$beta" >&2; exit 1; }
    # GitHub excludes prereleases from Latest. Keep beta builds discoverable until the first stable release.
    if grep -Eq '^v[0-9]+[.][0-9]+[.][0-9]+$' <<< "$tags"; then
        flags=(--prerelease)
    fi
fi
asset_dir=$(mktemp -d)
trap 'rm -rf -- "$asset_dir"' EXIT
primary="$asset_dir/AutoMorphe-$version.jar"
legacy="$asset_dir/morphe-desktop-$upstream-autoDL-$tag.jar"
cp -- "$jar" "$primary"
cp -- "$jar" "$legacy"
gh release create "$tag" "$primary" "$legacy" --target "$commit" \
    --title "AutoMorphe $version" --notes-file "$notes" "${flags[@]}"
