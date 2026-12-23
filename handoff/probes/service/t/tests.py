import json,glob,re
for f in glob.glob('t/out/test-*reload.log'):
    L=[json.loads(l)["fields"] for l in open(f)]
    s={(x["w"],x["n"]) for x in L}; last={}; o=0
    for x in L:
        if x["n"]<last.get(x["w"],-1): o+=1
        last[x["w"]]=x["n"]
    print("reload",len(L),len(s),"ooo",o)
n=lambda v:len([c for c in v.strip("[]").split(",") if c.strip()])
for f in glob.glob('t/out/test-*mutable.log'):
    L=[json.loads(l).get("fields",{}) for l in open(f)]
    L=[x for x in L if "size" in x]
    print("mutable wrong",sum(n(x["list"])!=x["size"] for x in L),"copy wrong",sum(n(x["safe"])!=x["size"] for x in L),"of",len(L))
