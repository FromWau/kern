# syntax=docker/dockerfile:1
# Local act runner image for kern's Linux workflows: mirrors the ubuntu-24.04 runner where it matters
# (glibc, uid 1001 with sudo, ANDROID_HOME) and leaves out what setup-java and Gradle fetch on demand.

ARG UBUNTU=ubuntu:24.04@sha256:168a88cc61bdd95c8f871e3903d4e0a525e340c2b28a70dadd6d1503ecc7c391
ARG TEMURIN=eclipse-temurin:25-jdk-noble@sha256:e1a6ad3d4280bd8c0e501c240b51c85534caf2322a2ae9156fc64ed263f3892f
ARG NODE=node:24-bookworm-slim@sha256:f3690d9da7fcdea20facb2f14f08cbd0f6e442164d8b4bae44f11e850597b48f

FROM ${TEMURIN} AS jdk
FROM ${NODE} AS node

FROM ${UBUNTU} AS android-sdk
ARG CMDLINE_TOOLS=17093898
ARG CMDLINE_TOOLS_SHA256=c71a5ad028f8cd0ed744b0876beb0007f93d082a7ba3e215685bb2b6420da9d3
# compileSdk from gradle/libs.versions.toml; 36.0.0 is AGP 9.5.1's default build-tools revision.
ARG SDK_PACKAGES="platforms;android-37.0 build-tools;36.0.0"
COPY --from=jdk /opt/java/openjdk /opt/java/openjdk
ENV JAVA_HOME=/opt/java/openjdk
RUN --mount=type=cache,target=/var/cache/apt,sharing=locked \
    --mount=type=cache,target=/var/lib/apt,sharing=locked \
    rm -f /etc/apt/apt.conf.d/docker-clean \
 && apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl unzip
RUN curl -fsSL -o /tmp/clt.zip "https://dl.google.com/android/repository/commandlinetools-linux-${CMDLINE_TOOLS}_latest.zip" \
 && echo "${CMDLINE_TOOLS_SHA256}  /tmp/clt.zip" | sha256sum -c - \
 && mkdir -p /opt/android-sdk/cmdline-tools \
 && unzip -q /tmp/clt.zip -d /opt/android-sdk/cmdline-tools \
 && mv /opt/android-sdk/cmdline-tools/cmdline-tools /opt/android-sdk/cmdline-tools/latest \
 && rm /tmp/clt.zip \
 && yes | /opt/android-sdk/cmdline-tools/latest/bin/sdkmanager --install ${SDK_PACKAGES} > /dev/null \
 && test -f /opt/android-sdk/platforms/android-37.0/android.jar \
 && rm -rf /opt/android-sdk/.temp /root/.android

FROM ${UBUNTU}
# tzdata: the C library reads zones from /usr/share/zoneinfo; zstd: actions/cache compresses with it; sudo: steps that call sudo, as on the hosted VM.
# libatomic1: the Node.js build Kotlin/JS downloads links against it, as the hosted image provides.
# musl-tools: musl-gcc builds kern:exec's spawn helper, which the workflows install on the hosted runner.
RUN --mount=type=cache,target=/var/cache/apt,sharing=locked \
    --mount=type=cache,target=/var/lib/apt,sharing=locked \
    rm -f /etc/apt/apt.conf.d/docker-clean \
 && apt-get update \
 && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
      ca-certificates curl git jq libatomic1 musl-tools procps sudo tar tzdata unzip xz-utils zip zstd \
 && git config --system --add safe.directory '*'

# The hosted runner's user: kern's permission tests skip themselves under root.
RUN useradd --uid 1001 --user-group --create-home --shell /bin/bash runner \
 && echo 'runner ALL=(ALL) NOPASSWD: ALL' > /etc/sudoers.d/runner \
 && mkdir -p /opt/hostedtoolcache /opt/android-sdk \
 && chown runner:runner /opt/hostedtoolcache /opt/android-sdk

COPY --from=node /usr/local/bin/node /usr/local/bin/node
# cmdline-tools (165 MB) stay behind: AGP reads the SDK folder itself; copy them too if a step calls sdkmanager.
COPY --from=android-sdk --chown=runner:runner /opt/android-sdk/licenses /opt/android-sdk/licenses
COPY --from=android-sdk --chown=runner:runner /opt/android-sdk/platforms /opt/android-sdk/platforms
COPY --from=android-sdk --chown=runner:runner /opt/android-sdk/build-tools /opt/android-sdk/build-tools
COPY --from=jdk /opt/java/openjdk /opt/java/openjdk

ENV LANG=C.UTF-8 \
    JAVA_HOME=/opt/java/openjdk \
    ANDROID_HOME=/opt/android-sdk \
    ANDROID_SDK_ROOT=/opt/android-sdk \
    RUNNER_TOOL_CACHE=/opt/hostedtoolcache \
    PATH=/opt/java/openjdk/bin:$PATH

USER runner
WORKDIR /home/runner
