#!/bin/zsh
cd /tmp/claude-1000/s/723638907577/scratchpad/qa-logger2/migration
for pace in ""; do for sig in TERM KILL; do for m in old; do
  ./run.sh $m kill $pace 2>/dev/null & 
  pid=$!; sleep 2.5
  kill -$sig $pid; wait $pid 2>/dev/null; code=$?
  python3 - $m $sig "$pace" $code <<'P'
import sys,struct,glob,gzip,re
m,sig,pace,code=sys.argv[1:]; d=f'work/{m}-kill/'
n=struct.unpack('>q',open(d+'count','rb').read(8))[0]
def ids(fs):
    s=[]; torn=0
    for f in fs:
        o=gzip.open if f.endswith('.gz') else open
        try:
          for l in o(f,'rb'):
            x=re.search(rb' - line (\d+)\n$',l)
            if x: s.append(int(x[1]))
            else: torn+=1
        except EOFError: torn+=1000000
    return s,torn
f,t=ids(sorted(glob.glob(d+'logs/orders*')))
c,ct=ids([d+'out.txt'])
print(f'{m} {sig} opt={pace} exit={code} logged={n} file missing={n-len(set(f))} dup={len(f)-len(set(f))} other={t} console missing={n-len(set(c))} files={len(glob.glob(d+"logs/*"))}', open(d+'err.txt').read()[95:400].strip()[:200])
P
  rm -rf work/$m-kill
done; done; done
