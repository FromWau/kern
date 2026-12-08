#!/usr/bin/env bash
# Runs kern's tests in Docker on four C libraries: .github/libc-matrix/run.sh [entry...] [-- gradle-args...]
# With no entry it runs all four; it builds what it runs first, then writes each entry's output to build/libc-matrix/.
# Its images stay, tagged kern-libc-matrix:<entry>, so a second run builds none; `docker rmi` them when done.
set -uo pipefail

here=$(cd "$(dirname "$0")" && pwd)
repo=$(git -C "$here" rev-parse --show-toplevel)

# The digests pin what was tested; refresh them before a release with `docker buildx imagetools inspect <tag>`.
temurin25=eclipse-temurin:25-jre@sha256:9d77fb5aea608a432ba5d27f56955e785b8f7f2f646672f702d1c662d4de556c
temurin22=eclipse-temurin:22-jre@sha256:a94532aaca0997d728c6f88927f2209d383a185fbbf7398c8dc41bf4ffd21118
temurin25musl=eclipse-temurin:25-jre-alpine@sha256:69c2a26e9894016e274c880fa542956d005b3755f84db765145185e87405bd89
trixie=debian:trixie@sha256:3cda3ca472ce45507a5109c6a3907093e24d9ae67d55954c9a07a45665dafba2
alma8=almalinux:8@sha256:768bedc30fe0a536adb0a65d2eddb7caad364e514fbddd0ae9e026975f590342
al2=amazonlinux:2@sha256:bd5f27d2bb8c3d27812a04d138e17721ab2d1bc714472d00afbb3658ca3346ee
# name|base image|JDK image|what fs's JVM tests run|whether the linuxX64 binaries run
matrix=(
  "control|$trixie|$temurin25|all|native"
  "glibc-2.28-jdk22|$alma8|$temurin22|all|native"
  "glibc-2.26|$al2|$temurin25|old-libc|native"
  # Kotlin/Native's linuxX64 binaries are glibc programs, which musl cannot start.
  "musl|$temurin25musl|$temurin25musl|all|jvm-only"
)
jvm_module=fs
native_modules=(exec fs)
# glibc 2.26 lacks statx: there fs answers Unsupported(OldLibc) for every call, which this one test pins.
old_libc_test=com.fromwau.kern.fs.OldLibcJvmTest

wanted=()
gradle_args=()
while (($#)); do
  if [[ $1 == -- ]]; then shift; gradle_args=("$@"); break; fi
  wanted+=("$1"); shift
done

group() { if [[ -n ${GITHUB_ACTIONS:-} ]]; then echo "::group::$1"; else echo "=== $1"; fi; }
endgroup() { if [[ -n ${GITHUB_ACTIONS:-} ]]; then echo "::endgroup::"; fi; }
fail() { if [[ -n ${GITHUB_ACTIONS:-} ]]; then echo "::error::$1"; else echo "FAILED: $1"; fi; failed+=("$1"); }

group "build the tests"
native_tasks=()
for module in "${native_modules[@]}"; do native_tasks+=(":$module:linkDebugTestLinuxX64"); done
(cd "$repo" && timeout 3600 ./gradlew -I "$here/jvm-test-launch.init.gradle.kts" \
  ":$jvm_module:libcMatrixJvmTest" "${native_tasks[@]}" "${gradle_args[@]}") || exit 1
endgroup

launch="$repo/$jvm_module/build/libc-matrix/jvmTest"
# The classpath names jars in Gradle's caches by absolute path: each caches folder is mounted where it is on the host.
mounts=(-v "$repo:$repo:ro")
declare -A caches=()
while IFS= read -r entry; do
  [[ $entry == "$repo"/* ]] && continue
  if [[ $entry != */caches/* ]]; then echo "outside the repo and Gradle's caches: $entry" >&2; exit 1; fi
  caches["${entry%%/caches/*}/caches"]=1
done < "$launch/classpath"
for dir in "${!caches[@]}"; do mounts+=(-v "$dir:$dir:ro"); done

# Not root, as the image's user; the host's own id, so the output stays the host user's.
uid=$(id -u)
if ((uid == 0)); then uid=1000; fi

container=""
trap '[[ -n $container ]] && docker kill "$container" >/dev/null 2>&1' EXIT

# Runs a command in the entry's image, its output kept in $out/$label.txt; answers the command's exit status.
run_in() {
  local label=$1 dir=$2; shift 2
  container="kern-libc-matrix-$name-$label-$$"
  # The inner timeout reports 124; the outer one and the kill catch a container that ignores it.
  timeout 1500 docker run --rm --init --name "$container" --network none \
    --tmpfs /tmp:exec,mode=1777 -e HOME=/tmp "${mounts[@]}" --env-file "$launch/env" \
    -w "$dir" "kern-libc-matrix:$name" timeout 1200 "$@" > "$out/$label.txt" 2>&1
  local status=$?
  docker kill "$container" >/dev/null 2>&1
  container=""
  tail -n 30 "$out/$label.txt"
  return "$status"
}

failed=()
for row in "${matrix[@]}"; do
  IFS='|' read -r name base jdk jvm native <<< "$row"
  if ((${#wanted[@]})) && [[ " ${wanted[*]} " != *" $name "* ]]; then continue; fi
  out="$repo/build/libc-matrix/$name"
  rm -rf "$out" && mkdir -p "$out"

  group "$name: image"
  if ! timeout 1800 docker build -q -t "kern-libc-matrix:$name" \
    --build-arg BASE="$base" --build-arg JDK_IMAGE="$jdk" --build-arg UID="$uid" "$here"; then
    fail "$name: the image did not build"; endgroup; continue
  fi
  endgroup

  java_cmd=(java "@$launch/args" execute --disable-banner --disable-ansi-colors --details=tree --fail-if-no-tests)
  group "$name: $jvm_module JVM tests ($jvm)"
  if [[ $jvm == old-libc ]]; then
    if ! run_in "$jvm_module-jvm" "$(< "$launch/dir")" "${java_cmd[@]}" --select-class "$old_libc_test"; then
      fail "$name: $old_libc_test failed"
    elif ! grep -qE '\[ +0 tests aborted +\]' "$out/$jvm_module-jvm.txt"; then
      fail "$name: $old_libc_test was skipped, so this C library has statx"
    fi
  elif ! run_in "$jvm_module-jvm" "$(< "$launch/dir")" "${java_cmd[@]}" --scan-classpath "$(< "$launch/test-classes")"
  then
    fail "$name: $jvm_module JVM tests failed"
  fi
  endgroup

  [[ $native == native ]] || continue
  for module in "${native_modules[@]}"; do
    group "$name: $module linuxX64 tests"
    if ! run_in "$module-native" "$repo/$module" "$repo/$module/build/bin/linuxX64/debugTest/test.kexe"; then
      fail "$name: $module linuxX64 tests failed"
    fi
    endgroup
  done
done

if ((${#failed[@]})); then
  printf 'libc matrix: %s\n' "${failed[@]}"
  exit 1
fi
echo "libc matrix: all green"
