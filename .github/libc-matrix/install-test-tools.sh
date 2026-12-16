#!/bin/sh
# The tests shell out to pgrep and pkill (procps), setsid (util-linux), setfacl (acl), bash, GNU grep's -zP and
# coreutils' own programs. time reads zones by their old names, such as US/Pacific, which Debian from trixie on keeps
# in tzdata-legacy.
set -eu
if command -v apk >/dev/null; then
  apk add --no-cache procps util-linux-misc acl bash coreutils grep
elif command -v apt-get >/dev/null; then
  apt-get update
  apt-get install -y --no-install-recommends procps util-linux acl tzdata-legacy
  rm -rf /var/lib/apt/lists/*
else
  pm=$(command -v dnf || command -v yum)
  # coreutils-single's sleep shows in /proc as /usr/bin/coreutils, which exec's pgrep "^sleep " never finds.
  if rpm -q coreutils-single >/dev/null 2>&1; then "$pm" swap -y coreutils-single coreutils; fi
  "$pm" install -y procps-ng util-linux acl shadow-utils
  "$pm" clean all
fi
