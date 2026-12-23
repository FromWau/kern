#!/bin/bash
# foldrun.sh fold|plain <command>: runs it as this user with TMPDIR on a tmpfs of its own at /mnt that ignores or heeds case.
kind=$1; shift
export FOLD_KIND=$kind FOLD_UID=$(id -u) FOLD_GID=$(id -g)
exec unshare -rm bash -c '
  if [ "$FOLD_KIND" = fold ]; then mount -t tmpfs -o casefold t /mnt && mkdir /mnt/d && chattr +F /mnt/d; else mount -t tmpfs t /mnt && mkdir /mnt/d; fi || exit 99
  touch /mnt/d/Probe; [ -e /mnt/d/pROBE ] && echo "ignores case" || echo "heeds case"; rm /mnt/d/Probe
  export TMPDIR=/mnt/d; exec unshare -U --map-user="$FOLD_UID" --map-group="$FOLD_GID" "$@"' _ "$@"
