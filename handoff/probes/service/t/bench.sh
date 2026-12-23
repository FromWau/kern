. /tmp/claude-1000/s/723638907577/scratchpad/qa-logger2/service/t/env.sh
m=t/out/mnt; mount -t tmpfs -o size=3g none $m
for v in jvm nat; do [ $v = jvm ] && L=$JX || L=$NX; echo "== $v"; timeout 150 $L bench $m/$v 2>&1 | grep -v Picked | sort; done; umount $m
