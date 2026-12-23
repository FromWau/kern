r="timeout 15"
for k in n j; do echo "######## $k"
echo "# hang"; $r ./s $k trial hang; echo "exit $?"
echo "# unconfigured"; $r ./s $k trial unconfigured 2>/dev/null
echo "# noclose"; $r ./s $k trial noclose | wc -l
for m in close noclose; do echo "# hook $m"; rm -f tmp/x; $r ./s $k trial hook tmp/x $m;echo "exit $?"; cat tmp/x; done
echo "# flood"; rm -f tmp/x; $r ./s $k trial flood tmp/x;echo "exit $?"; ls -la tmp/x; python3 -c "
import re
seen={}
gap=0
for l in open('tmp/x'):
    m=re.search(r't(\d+) i(\d+)$',l)
    if not m: print(l.strip()[:200]); continue
    t,i=map(int,m.groups())
    if i!=seen.get(t,-1)+1: gap+=1
    seen[t]=i
print('gaps',gap,'lines',sum(seen.values())+len(seen))"; rm tmp/x
echo "# throws"; d=no; [ $k = j ] && d=deep; $r ./s $k trial throws tmp/x $d 2>&1 | cut -c1-170 | grep -v -E "^ *.?at " | uniq | head -50; echo "--file:"; grep -v -E "^ +.?at" tmp/x | cut -c1-200 | uniq | head -30; rm tmp/x
echo "# chars";  $r ./s $k trial chars tmp/x 2>&1 | cat -v; cat -v tmp/x; rm tmp/x
done
