. /tmp/claude-1000/s/723638907577/scratchpad/qa-logger2/service/t/env.sh
m=t/out/mnt; mkdir -p $m; mount -t tmpfs -o size=400m none $m
for x in "10000 ls" "10000 wait:1000" "250000 ls" "250000 wait:1000"; do for v in jvm nat; do [ $v = jvm ] && L=$JX || L=$NX
 set -- $x; f=$m/$v-$1-${2%:*}.log
 echo "== $v capacity $1 $2"; timeout 100 $L burst $f 16 12500 0 $1 $2 - 2>&1 | grep -v Picked | cut -c1-420; python3 t/check.py $f
done; done; umount $m
