#!/usr/bin/env bash
# Runs every linked Android NDK test binary on the device adb reaches (ANDROID_SERIAL picks one), each under a hard
# timeout, and writes one JUnit-style XML per binary.
# Usage: run-android-native-tests.sh <results dir> <timeout seconds per binary> <target>...
# A target is androidNativeX64, androidNativeX86, androidNativeArm64 or androidNativeArm32; its binaries are
# */build/bin/<target>/debugTest/test.kexe. Kotlin/Native gives Android NDK targets no test task, so each binary gets
# the variables its module's linuxX64 test task sets (build/remote-tests/linuxX64.json) that name no file of the
# checkout, as those files are not on the device.
set -uo pipefail

results="$1"
limit="$2"
shift 2
device_root=/data/local/tmp/kern
mkdir -p "$results"

xml_escape() {
    tr -d '\000-\010\013\014\016-\037' | sed -e 's/&/\&amp;/g' -e 's/</\&lt;/g' -e 's/>/\&gt;/g' -e 's/"/\&quot;/g'
}

# One word for the device's shell, which is mksh: single quotes, each quote inside closed and escaped.
quote() { printf "'%s'" "${1//\'/\'\\\'\'}"; }

abi_of() {
    case "$1" in
        androidNativeX64) echo x86_64 ;;
        androidNativeX86) echo x86 ;;
        androidNativeArm64) echo arm64-v8a ;;
        androidNativeArm32) echo armeabi-v7a ;;
        *) return 1 ;;
    esac
}

abis="$(timeout 60 adb shell getprop ro.product.cpu.abilist | tr -d '\r')"
echo "device ABIs: $abis"

status=0
count=0
for target in "$@"; do
    if ! abi="$(abi_of "$target")"; then
        echo "::error::$target is no Android NDK target"
        status=1
        continue
    fi
    if [[ ",$abis," != *",$abi,"* ]]; then
        echo "::error::$target needs $abi, which this device does not run ($abis)"
        status=1
        continue
    fi
    found=0
    while IFS= read -r -d '' binary; do
        found=1
        module="${binary%/build/bin/*}"
        module="${module#./}"
        task=":${module//\//:}:$target"
        name="${module//\//_}_$target"
        dir="$device_root/$target/$module"
        log="$results/$name.log"
        count=$((count + 1))

        vars=()
        manifest="$module/build/remote-tests/linuxX64.json"
        if [[ -f "$manifest" ]]; then
            mapfile -d '' -t vars < <(jq -j '(.root // "") as $root | .tests[0].environment // {} | to_entries[]
                | select($root == "" or (.value | startswith($root) | not))
                | "\(.key)=\(.value)\u0000"' "$manifest")
        fi
        command="cd $(quote "$dir") && exec env"
        for var in "${vars[@]}"; do command+=" $(quote "$var")"; done
        command+=" ./test.kexe"

        echo "::group::$task"
        start=$SECONDS
        # adb shell reads its standard input, which would swallow the list of binaries.
        {
            timeout 120 adb shell "rm -rf $(quote "$dir") && mkdir -p $(quote "$dir")" &&
                timeout 300 adb push "$binary" "$dir/test.kexe" &&
                timeout 60 adb shell "chmod 755 $(quote "$dir/test.kexe")" &&
                timeout -k 30 "$limit" adb shell "$command"
        } </dev/null >"$log" 2>&1
        code=$?
        elapsed=$((SECONDS - start))
        cat "$log"
        echo "::endgroup::"

        failure=""
        # 137 is also a SIGKILL from elsewhere, such as the low-memory killer, well before the limit.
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
            printf '  <testcase classname="%s" name="%s" time="%d">\n' "$task" "${binary#./}" "$elapsed"
            if [[ -n "$failure" ]]; then printf '    <failure message="%s"/>\n' "$failure"; fi
            printf '    <system-out>'
            xml_escape <"$log"
            printf '</system-out>\n  </testcase>\n</testsuite>\n'
        } >"$results/$name.xml"
    done < <(find . -path "*/build/bin/$target/debugTest/test.kexe" -print0 | sort -z)
    if [[ $found -eq 0 ]]; then
        echo "::error::no $target test binaries"
        status=1
    fi
done

if [[ $count -eq 0 ]]; then
    echo "::error::no test binaries ran"
    exit 1
fi
exit "$status"
