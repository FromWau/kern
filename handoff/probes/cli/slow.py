import subprocess,sys,time,os
# stderr is a pipe nobody reads
r,w=os.pipe()
t=time.time()
p=subprocess.Popen(sys.argv[1:],stdout=None,stderr=w)
try: x=p.wait(12)
except subprocess.TimeoutExpired: p.kill(); x="HUNG 12s"
print("exit",x,"after %.0f ms"%((time.time()-t)*1000))
