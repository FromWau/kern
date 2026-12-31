#!/bin/bash
# run.sh <forks> <names...>: alternating fresh JVMs, median of each measure in ns
B=/home/fromml/.cache/kern-l1/bench; cd $B; N=$1; shift; CP=$(cat cp.txt); rm -f *.out
for i in $(seq $N); do for v in "$@"; do timeout 60 taskset -c 2-7 java -Xms1g -Xmx1g -cp bench.jar:$v/logger.jar:$CP BenchKt 2>/dev/null >> $v.out; done; done
python3 - "$@" <<'PY'
import sys,statistics as s
r={}
for v in sys.argv[1:]:
    rows=[l.split() for l in open(v+'.out')]
    r[v]={rows[0][k]:sorted(float(x[k+1]) for x in rows) for k in range(0,len(rows[0]),2)}
    print(v,len(rows),'runs')
b=sys.argv[1]
for m in r[b]:
    print(f'{m:9}',*(f'{v}: {s.median(r[v][m]):9.1f} [{r[v][m][0]:.1f}..{r[v][m][-1]:.1f}] {100*(s.median(r[v][m])/s.median(r[b][m])-1):+5.1f}%' for v in sys.argv[1:]))
PY
