#!/usr/bin/env bash
# Publish a verified autoDL build using the Morphe version embedded in its JAR.
set -euo pipefail

if [[ $# != 4 ]]; then
    echo "Usage: $0 <autoDL tag> <commit SHA> <executable JAR> <release notes file>" >&2
    exit 2
fi
tag=$1
commit=$2
jar=$3
notes=$4

if [[ ! $tag =~ ^v[0-9]+\.[0-9]+\.[0-9]+(-[A-Za-z0-9.-]+)?$ || ! $commit =~ ^[0-9a-f]{40}$ ]]; then
    echo 'Expected an autoDL version tag and a full commit SHA.' >&2
    exit 2
fi

autodl_version=$(unzip -p "$jar" app/morphe/cli/version.properties | sed -n "s/^autoDLVersion=//p")
[[ "v$autodl_version" == "$tag" ]] || { echo "autoDL tag does not match JAR" >&2; exit 1; }

morphe_version=$(unzip -p "$jar" META-INF/MANIFEST.MF |
    awk -F ': ' '$1 == "Implementation-Version" { sub(/\r$/, "", $2); print $2 }')
if [[ ! $morphe_version =~ ^[0-9]+\.[0-9]+\.[0-9]+([+-][A-Za-z0-9.+-]+)?$ ]]; then
    echo 'The Morphe implementation version could not be read from the JAR.' >&2
    exit 1
fi

asset_dir=$(mktemp -d)
trap 'rm -rf -- "$asset_dir"' EXIT
cp -- "$jar" "$asset_dir/morphe-desktop-$morphe_version-autoDL-$tag.jar"

gh release create "$tag" "$asset_dir/morphe-desktop-$morphe_version-autoDL-$tag.jar" \
    --target "$commit" --title "Morphe Desktop $morphe_version - autoDL $tag" \
    --notes-file "$notes" --latest
