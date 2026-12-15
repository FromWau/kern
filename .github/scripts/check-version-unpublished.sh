#!/usr/bin/env bash
# Fails when the catalog's kernVersion is already released: listed in any published module's maven-metadata.xml,
# or, before a release (mode pr), already tagged; at release time (mode release), already a GitHub release, or not
# the version the pushed tag names. An answer that leaves this unknown fails too.
# A module with kern.publish=false (test-support) has no metadata, so it reads as never published.
set -euo pipefail

mode="${1:?usage: check-version-unpublished.sh pr|release}"
case "$mode" in
    pr | release) ;;
    *) echo "::error::unknown mode $mode (expected pr or release)"; exit 2 ;;
esac
repository="https://maven.frommhund.xyz/releases/com/fromwau/kern"
version="$(sed -nE 's/^kernVersion = "([^"]*)".*/\1/p' gradle/libs.versions.toml)"
[[ -n "$version" ]] || { echo "::error::no kernVersion in gradle/libs.versions.toml"; exit 1; }
tag="v$version"
failed=0
modules=0

# The published modules are the ones applying the kern-module convention.
while IFS= read -r -d '' build; do
    modules=$((modules + 1))
    module="$(basename "$(dirname "$build")")"
    metadata="$(mktemp)"
    if ! status="$(curl -sS --max-time 30 -o "$metadata" -w '%{http_code}' "$repository/$module/maven-metadata.xml")"
    then
        echo "::error::$module: maven-metadata.xml could not be fetched, so whether $version is published is unknown"
        failed=1
        rm -f "$metadata"
        continue
    fi
    case "$status" in
        404) echo "$module: never published" ;;
        200)
            if grep -qF "<version>$version</version>" "$metadata"; then
                echo "::error::$module $version is already published on maven.frommhund.xyz"
                failed=1
            else
                echo "$module: $version not published yet"
            fi
            ;;
        *)
            echo "::error::$module: maven-metadata.xml answered HTTP $status, so whether $version is published is unknown"
            failed=1
            ;;
    esac
    rm -f "$metadata"
done < <(grep -lZF 'id("kern-module")' -- */build.gradle.kts)

if ((modules == 0)); then
    echo "::error::no published module found (no build.gradle.kts applies kern-module)"
    failed=1
fi

case "$mode" in
    pr)
        if [[ -n "$(git ls-remote --tags origin "refs/tags/$tag")" ]]; then
            echo "::error::the tag $tag already exists: bump kernVersion in gradle/libs.versions.toml"
            failed=1
        fi
        ;;
    release)
        if [[ "${GITHUB_REF_NAME:-}" != "$tag" ]]; then
            echo "::error::tag ${GITHUB_REF_NAME:-<none>}, but gradle/libs.versions.toml has kernVersion $version"
            failed=1
        fi
        # gh fills {owner}/{repo} from this checkout (or GH_REPO). It exits non-zero on any failure, so the HTTP status
        # tells a missing release from an unknown answer.
        release_status="$({ gh api --include "repos/{owner}/{repo}/releases/tags/$tag" 2> /dev/null || true; } \
            | awk 'NR == 1 { print $2 }')"
        case "$release_status" in
            404) echo "GitHub release $tag: none yet" ;;
            200)
                echo "::error::a GitHub release $tag already exists"
                failed=1
                ;;
            *)
                echo "::error::the GitHub release lookup answered HTTP ${release_status:-<none>}," \
                    "so whether a release $tag exists is unknown"
                failed=1
                ;;
        esac
        ;;
esac

exit "$failed"
