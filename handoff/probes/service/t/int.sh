. /tmp/claude-1000/s/723638907577/scratchpad/qa-logger2/service/t/env.sh
m=t/out/mnti; mkdir -p $m
for v in jvm nat; do [ $v = jvm ] && L=$JX || L=$NX
for k in "INT 300m" "TERM 1m"; do set -- $k; mount -t tmpfs -o size=$2 none $m
python3 - $1 $L burst $m/a.log 16 1000000 5 10000 wait:1000 - <<'P'
import sys,subprocess,time,signal
s,*cmd=sys.argv[1:]
p=subprocess.Popen(cmd,stdout=subprocess.PIPE,stderr=subprocess.STDOUT); time.sleep(2.5)
t=time.time(); p.send_signal(getattr(signal,'SIG'+s))
out=p.communicate(timeout=20)[0].decode()
print("==",cmd[0][-9:],s,"rc",p.returncode,"%.2fs"%(time.time()-t)); print("\n".join(l[:230] for l in out.splitlines() if "Picked" not in l))
P
python3 t/check.py $m/a.log | cut -c1-200; umount $m; done; done
