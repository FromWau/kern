import subprocess,sys,time,os,statistics as st,resource
n=int(sys.argv[1]); cmds=sys.argv[2:]; T=[[] for _ in cmds]; R=[[] for _ in cmds]
for i in range(n+1):
    for j,c in enumerate(cmds):          # interleaved, so load hits all alike
        if os.path.exists("tmp/b.log"): os.remove("tmp/b.log")
        t=time.perf_counter(); p=subprocess.Popen(["./s"]+c.split(),stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        _,s,ru=os.wait4(p.pid,0); d=time.perf_counter()-t
        if i: T[j].append(d*1000); R[j].append(ru.ru_utime*1000+ru.ru_stime*1000)
for c,t,r in zip(cmds,T,R): print("%-45s median %7.1f min %7.1f max %7.1f ms, cpu %7.0f"%(c,st.median(t),min(t),max(t),st.median(r)))
