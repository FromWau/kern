import subprocess,sys,time,signal,os
# sig.py SIG delay args...
s=getattr(signal,sys.argv[1]); 
p=subprocess.Popen(sys.argv[3:],stdout=subprocess.DEVNULL,stderr=open("tmp/err","w"),restore_signals=True,preexec_fn=lambda: signal.signal(signal.SIGINT,signal.SIG_DFL))
time.sleep(float(sys.argv[2])); t=time.time(); p.send_signal(s)
try: r=p.wait(20)
except subprocess.TimeoutExpired: p.kill(); r="HUNG"
print("exit",r,"after signal %.0f ms"%((time.time()-t)*1000)); print(open("tmp/err").read()[-600:])
