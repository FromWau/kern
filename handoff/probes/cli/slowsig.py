import subprocess,sys,time,os,signal
r,w=os.pipe()
p=subprocess.Popen(sys.argv[2:],stdout=subprocess.DEVNULL,stderr=w)
time.sleep(float(sys.argv[1])); t=time.time(); p.send_signal(signal.SIGTERM)
try: x=p.wait(15)
except subprocess.TimeoutExpired:
    p.send_signal(signal.SIGTERM)
    try: x="HUNG 15s, then second TERM: %s"%p.wait(5)
    except subprocess.TimeoutExpired: p.kill(); x="HUNG twice"
print("exit",x,"%.0f ms after TERM"%((time.time()-t)*1000))
