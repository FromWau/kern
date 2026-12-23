import re,collections
T=re.compile(r'^(\d{4}-\d\d-\d\d )?\d\d:\d\d:\d\d[.,]\d{3}')
import sys
LOOSE=len(sys.argv)>1
def recs(p,frames):
    out=[]
    for l in open(p):
        l=l.rstrip('\n')
        if l.startswith('    '): l=l[4:]
        l=re.sub(r'(\d+) common frames omitted',r'\1 more',l)
        if LOOSE: l=l.replace('\\\\','\\'); l=re.sub(r'^(\S+ \[)[^\]]*(\] \S+ +(org|com|coro|o)\.)',r'\1\2',l) if len(l.split()[0])==12 else re.sub(r'^(\S+ \S+ \S+ +\[)[^\]]*(\] (org|com|coro|o)\.)',r'\1\2',l)
        if LOOSE and MODE=='bridge': l=re.sub(r'\[(main|worker-\d)\]|\[\]','[]',l,count=1)
        if T.match(l):
            l=T.sub('T',l); l=re.sub(r'127\.0\.0\.1:\d+','HOST',l); l=re.sub(r'ex-0*\d+|ep-0*\d+','ID',l); l=re.sub(r'\d+(\.\d+)? ?ms|0x[0-9a-f]+|localport \d+','N',l);l=re.sub(r'127\.0\.0\.1:?\d*','H',l); l=re.sub('Date: .*GMT','Date',l); l=re.sub('DefaultDispatcher-worker-\\d+( @\\S+)?','DD',l)
            out.append([l])
        elif out:
            if l.startswith('\tat ') and not frames: continue
            if ' more' in l and not frames: l='...'
            out[-1].append(l)
        else: print('orphan',l)
    return ['\n'.join(x) for x in out]
for m,fr in (('bridge',True),('new',False)):
    MODE=m
    for f in ('out.txt','logs/orders.log','logs/audit.log'):
        a=recs(f'work/old-compare/{f}',fr); b=recs(f'work/{m}-compare/{f}',fr)
        ca,cb=collections.Counter(a),collections.Counter(b)
        d1,d2=ca-cb,cb-ca
        print(m,f,'old',len(a),'new',len(b),'only old',sum(d1.values()),'only new',sum(d2.values()))
        for d in (d1,d2): 
            for x in list(d)[:3]: print('   ','-+'[d is d2],x[:260].replace('\n','|'))
        th=lambda r:(re.search(r'\[([^\]]*)\]',r) or [0,'?'])[1]
        if 'audit' not in f:
            ok=all([x for x in a if th(x)==t and x in cb]==[x for x in b if th(x)==t and x in ca] for t in {th(x) for x in a} if t!='DD')
            print('    same order per thread:',ok)
