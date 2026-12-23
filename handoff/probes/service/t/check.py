import json,sys,collections
seen=collections.Counter();bad=0;other=[];last={};ooo=0;lv=collections.Counter();skipped=0
for f in sys.argv[1:]:
    n=0
    for raw in open(f,'rb'):
        n+=1
        try: o=json.loads(raw)
        except Exception: bad+=1; print("BAD",f,n,raw[:80],len(raw)); continue
        fl=o.get("fields",{})
        if "job" in fl:
            lv[(o["tag"],o["level"])]+=1
            seen[(fl["job"],o["level"])]+=1
            if o["level"]=="INFO":
                w=fl["worker"]
                if fl["n"]<last.get(w,-1): ooo+=1
                last[w]=fl["n"]
        else:
            if "fields" in fl: skipped+=1
            other.append((o["tag"],o["level"],o["message"][:110],str(fl)[:120]))
print("info",sum(1 for k in seen if k[1]=="INFO"),"dup",sum(v-1 for v in seen.values()),"bad",bad,"outoforder",ooo,dict(lv),"files",len(sys.argv)-1)
c=collections.Counter((a,b,m) for a,b,m,_ in other if a!="bad"); print("other",len(other),c.most_common(5))
b=collections.Counter(f.split("'k'")[0]+f.split("'fields'")[-1] if "'fields'" in f else f.split("'k'")[0] for a,_,_,f in other if a=="bad"); print("badlog",b.most_common(8)) if b else None
