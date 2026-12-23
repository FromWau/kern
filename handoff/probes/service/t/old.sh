. /tmp/claude-1000/s/723638907577/scratchpad/qa-logger2/service/t/env.sh
m=t/out/mnto; mkdir -p $m; mount -t tmpfs -o size=900m none $m
for v in jvm nat; do [ $v = jvm ] && L=$JX || L=$NX
 for s in move gz; do d=$m/$v-$s; mkdir $d
  timeout 60 $L burst $d/a.log 8 25000 10 10000 wait:1000 - >$d/o 2>&1 & p=$!
  for i in 1 2 3 4 5; do sleep 0.45; [ -f $d/a.log ] || continue; mv $d/a.log $d/a.log.$i; [ $s = gz ] && gzip -q $d/a.log.$i; done
  wait $p; echo "== $v $s"; grep -E 'logged|lost|^close' $d/o | cut -c1-120
  set +f; for g in $d/*.gz; do [ -f $g ] && zcat $g > ${g%.gz}; done
  python3 t/check.py $(ls -v $d/a.log.[0-9] ) $( [ -f $d/a.log ] && echo $d/a.log); set -f
 done
 echo "== $v debug"; timeout 30 $L debug $m/$v-d.log 4 2000 1 10000 wait:1000 - 2>&1 | grep -v Picked | cut -c1-100; python3 t/check.py $m/$v-d.log
 echo "== $v crash"; timeout 30 $L crash $m/$v-c.log 4 100000 5 10000 wait:1000 - >$m/c 2>&1; echo rc $?; python3 t/check.py $m/$v-c.log; grep -c 'boom' $m/$v-c.log
 for s in TERM INT; do timeout 40 $L burst $m/$v-$s.log 16 1000000 5 10000 wait:1000 - >$m/s 2>&1 & p=$!; sleep 1.5; pkill -$s -P $p; wait $p; echo "== $v $s rc $?"; grep -E 'lost|joined' $m/s|cut -c1-160; python3 t/check.py $m/$v-$s.log; done
done; umount $m
