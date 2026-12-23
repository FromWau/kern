. /tmp/claude-1000/s/723638907577/scratchpad/qa-logger2/service/t/env.sh
m=t/out/mntc; mkdir -p $m
for v in $1; do [ $v = jvm ] && L=$JX || L=$NX
 for d in ls wait:100; do
 mount -t tmpfs -o size=6m none $m; o=t/out/chaos-$v-${d%:*}.txt
 $L chaos $m/a.log 8 1000000 2 10000 $d 1000000:200 > $o 2>&1 & p=$!
 sleep 4; a=$(ls $m | wc -l); df -k $m | tail -1; mount --options-mode ignore -o remount,size=300m none $m; sleep 3
 s=$(date +%s%N); kill -TERM $p; timeout 25 tail --pid=$p -f /dev/null; echo "== $v $d stop $(( ($(date +%s%N)-s)/1000000 )) ms, files at full $a"; kill -0 $p 2>/dev/null && { echo STILL ALIVE; kill -9 $p; }; wait $p; echo rc $?
 grep -vE '^    |^	|Picked' $o | cut -c1-330 | sort | uniq -c | sort -rn | head -14
 set +f; python3 t/check.py $(ls -v $m/a.log.[0-9]* | tac) $m/a.log; ls -la $m | awk '{print $5}' | sort -n | tail -2; set -f; umount $m
done; done
