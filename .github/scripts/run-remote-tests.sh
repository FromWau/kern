#!/usr/bin/env bash
# Runs every test binary in a manifest that the kmp-remote-tests convention wrote, each in its working directory with
# its environment under a hard timeout, and writes one JUnit-style XML per binary.
# Usage: run-remote-tests.sh <manifest.json> <results dir> [timeout seconds per binary, default 900]
set -uo pipefail

manifest="$1"
results="$2"
limit="${3:-900}"
here="$PWD"
mkdir -p "$results"

# Paths in the environment point into the checkout the binaries were built in; this one may lie elsewhere.
built_in="$(jq -r '.root // ""' "$manifest")"

xml_escape() {
    tr -d '\000-\010\013\014\016-\037' | sed -e 's/&/\&amp;/g' -e 's/</\&lt;/g' -e 's/>/\&gt;/g' -e 's/"/\&quot;/g'
}

status=0
count=0
while IFS= read -r test; do
    task="$(jq -r .task <<<"$test")"
    binary="$here/$(jq -r .binary <<<"$test")"
    workdir="$(jq -r .workingDir <<<"$test")"
    [[ "$workdir" == /* ]] || workdir="$here/$workdir"
    mapfile -d '' -t vars < <(jq -j --arg from "$built_in" --arg to "$here" '
        .environment | to_entries[]
        | .value |= (if $from != "" and (. == $from or startswith($from + "/"))
            then $to + .[($from | length):] else . end)
        | "\(.key)=\(.value)\u0000"' <<<"$test")
    mapfile -d '' -t args < <(jq -j '.args[] | "\(.)\u0000"' <<<"$test")

    name="${task#:}"
    name="${name//:/_}"
    log="$results/$name.log"
    count=$((count + 1))
    echo "::group::$task"
    start=$SECONDS
    # GitHub's runner starts a step with SIGPIPE ignored, which every child inherits and no shell can trap back; the
    # tests expect it at its default, as a terminal's shell gives it.
    (cd "$workdir" && timeout -k 30 "$limit" env --default-signal=PIPE "${vars[@]}" "$binary" "${args[@]}") >"$log" 2>&1
    code=$?
    elapsed=$((SECONDS - start))
    cat "$log"
    echo "::endgroup::"

    failure=""
    # 137 is also a SIGKILL from elsewhere, such as the OOM killer, well before the limit.
    if ((code == 124 || (code == 137 && elapsed >= limit))); then
        failure="timed out after ${limit}s"
    elif ((code > 128)); then
        failure="killed by signal $((code - 128))"
    elif ((code != 0)); then
        failure="exited with $code"
    fi
    if [[ -n "$failure" ]]; then
        echo "::error::$task $failure"
        status=1
    fi
    {
        printf '<?xml version="1.0" encoding="UTF-8"?>\n'
        printf '<testsuite name="%s" tests="1" failures="%d" errors="0" time="%d">\n' \
            "$task" "$([[ -n "$failure" ]] && echo 1 || echo 0)" "$elapsed"
        printf '  <testcase classname="%s" name="%s" time="%d">\n' "$task" "${binary#"$here"/}" "$elapsed"
        if [[ -n "$failure" ]]; then printf '    <failure message="%s"/>\n' "$failure"; fi
        printf '    <system-out>'
        xml_escape <"$log"
        printf '</system-out>\n  </testcase>\n</testsuite>\n'
    } >"$results/$name.xml"
done < <(jq -c '.tests[]' "$manifest")

if [[ $count -eq 0 ]]; then
    echo "::error::no test binaries in $manifest"
    exit 1
fi
exit "$status"
