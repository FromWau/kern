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
# name|base image|JDK image|whether the C library has statx and memfd_create|whether the linuxX64 binaries run
matrix=(
  "control|$trixie|$temurin25|statx|native"
  "glibc-2.28-jdk22|$alma8|$temurin22|statx|native"
  "glibc-2.26|$al2|$temurin25|old-libc|native"
  # Kotlin/Native's linuxX64 binaries are glibc programs, which musl cannot start.
  "musl|$temurin25musl|$temurin25musl|statx|jvm-only"
)
# The modules whose JVM code calls the C library itself; every module's linuxX64 tests run, from its manifest.
jvm_modules=(fs exec socket)
# glibc 2.26 lacks statx and memfd_create: there fs answers Unsupported(OldLibc) for every call and exec for every
# start, which one test of each pins, and a test that makes its files through kern's fs cannot run. A module not named
# here runs all its JVM tests there.
declare -A old_libc_only=(
  [fs]=com.fromwau.kern.fs.OldLibcJvmTest
  [exec]=com.fromwau.kern.exec.OldLibcJvmTest
)
# socket's classes whose socket files lie in a scratch folder made through fs, or that read /proc through it.
declare -A old_libc_excluded=(
  [socket]='.*\.(ConnectTest|DispatcherTest|FdPassingTest|NativeAccessDeniedJvmTest|PollerLifecycleTest|ReadmeSnippetsTest|UnixSocketServerTest|UnixSocketTest)'
)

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
jvm_tasks=()
for module in "${jvm_modules[@]}"; do jvm_tasks+=(":$module:libcMatrixJvmTest"); done
(cd "$repo" && timeout 3600 ./gradlew -I "$here/jvm-test-launch.init.gradle.kts" \
  "${jvm_tasks[@]}" linuxX64TestBinaries linuxX64RemoteTestManifest "${gradle_args[@]}") || exit 1
endgroup

# Every module's linuxX64 test binaries, each with the working directory, arguments and environment its test task
# sets, from the kmp-remote-tests convention's manifests; their paths name the repo, which the containers mount where
# it is.
manifest="$repo/build/libc-matrix/linuxX64.json"
mkdir -p "$repo/build/libc-matrix"
find "$repo" -path "$repo/build-logic" -prune -o -path '*/build/remote-tests/linuxX64.json' -print0 | sort -z |
  xargs -0 -r cat | jq -s '{tests: (map(.tests) | add // [])}' > "$manifest" || exit 1
native_count=$(jq '.tests | length' "$manifest")
if ((native_count == 0)); then echo "no linuxX64 test binaries in $manifest" >&2; exit 1; fi

# The classpath names jars in Gradle's caches by absolute path: each caches folder is mounted where it is on the host.
mounts=(-v "$repo:$repo:ro")
declare -A caches=()
for module in "${jvm_modules[@]}"; do
  while IFS= read -r entry; do
    [[ $entry == "$repo"/* ]] && continue
    if [[ $entry != */caches/* ]]; then echo "outside the repo and Gradle's caches: $entry" >&2; exit 1; fi
    caches["${entry%%/caches/*}/caches"]=1
  done < "$repo/$module/build/libc-matrix/jvmTest/classpath"
done
for dir in "${!caches[@]}"; do mounts+=(-v "$dir:$dir:ro"); done

# Not root, as the image's user; the host's own id, so the output stays the host user's.
uid=$(id -u)
if ((uid == 0)); then uid=1000; fi

container=""
trap '[[ -n $container ]] && docker kill "$container" >/dev/null 2>&1' EXIT

# Runs a command in the entry's image in folder $2 with the variables in file $3, its output kept in $out/$1.txt;
# answers the command's exit status.
run_in() {
  local label=$1 dir=$2 env_file=$3; shift 3
  container="kern-libc-matrix-$name-$label-$$"
  # The inner timeout reports 124; the outer one and the kill catch a container that ignores it.
  timeout 1500 docker run --rm --init --name "$container" --network none \
    --tmpfs /tmp:exec,mode=1777 -e HOME=/tmp "${mounts[@]}" --env-file "$env_file" \
    -w "$dir" "kern-libc-matrix:$name" timeout 1200 "$@" > "$out/$label.txt" 2>&1
  local status=$?
  docker kill "$container" >/dev/null 2>&1
  container=""
  tail -n 30 "$out/$label.txt"
  return "$status"
}

failed=()
for row in "${matrix[@]}"; do
  IFS='|' read -r name base jdk libc native <<< "$row"
  if ((${#wanted[@]})) && [[ " ${wanted[*]} " != *" $name "* ]]; then continue; fi
  out="$repo/build/libc-matrix/$name"
  rm -rf "$out" && mkdir -p "$out"

  group "$name: image"
  if ! timeout 1800 docker build -q -t "kern-libc-matrix:$name" \
    --build-arg BASE="$base" --build-arg JDK_IMAGE="$jdk" --build-arg UID="$uid" "$here"; then
    fail "$name: the image did not build"; endgroup; continue
  fi
  endgroup

  for module in "${jvm_modules[@]}"; do
    launch="$repo/$module/build/libc-matrix/jvmTest"
    selection=(--scan-classpath "$(< "$launch/test-classes")")
    only_old_libc=""
    if [[ $libc == old-libc && -n ${old_libc_only[$module]:-} ]]; then
      only_old_libc=${old_libc_only[$module]}
      selection=(--select-class "$only_old_libc")
    elif [[ $libc == old-libc && -n ${old_libc_excluded[$module]:-} ]]; then
      selection+=(--exclude-classname "${old_libc_excluded[$module]}")
    fi
    group "$name: $module JVM tests${only_old_libc:+ ($only_old_libc only)}"
    if ! run_in "$module-jvm" "$(< "$launch/dir")" "$launch/env" java "@$launch/args" execute --disable-banner \
      --disable-ansi-colors --details=tree --fail-if-no-tests "${selection[@]}"; then
      fail "$name: $module JVM tests failed"
    elif [[ -n $only_old_libc ]] && ! grep -qE '\[ +0 tests aborted +\]' "$out/$module-jvm.txt"; then
      fail "$name: $module's old-libc tests were skipped, so this C library is not old"
    fi
    endgroup
  done

  [[ $native == native ]] || continue
  for ((i = 0; i < native_count; i++)); do
    test=$(jq -c ".tests[$i]" "$manifest")
    task=$(jq -r .task <<< "$test")
    label=${task#:}
    label=${label//:/_}
    workdir=$(jq -r .workingDir <<< "$test")
    [[ $workdir == /* ]] || workdir="$repo/$workdir"
    group "$name: $task"
    # docker's --env-file holds one variable a line.
    if ! jq -e '[.environment[] | select(contains("\n"))] | length == 0' <<< "$test" > /dev/null; then
      fail "$name: $task's environment holds a line break"; endgroup; continue
    fi
    jq -r '.environment | to_entries[] | "\(.key)=\(.value)"' <<< "$test" > "$out/$label.env"
    mapfile -d '' -t args < <(jq -j '.args[] | "\(.)\u0000"' <<< "$test")
    if ! run_in "$label" "$workdir" "$out/$label.env" "$repo/$(jq -r .binary <<< "$test")" "${args[@]}"; then
      fail "$name: $task failed"
    fi
    endgroup
  done
done

if ((${#failed[@]})); then
  printf 'libc matrix: %s\n' "${failed[@]}"
  exit 1
fi
echo "libc matrix: all green"
