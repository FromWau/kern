import subprocess,os,time,sys,threading,signal
# The console is a pipe that is open but never read.
def one(how,which,both):
    r,w=os.pipe(); t=time.time()
    null=subprocess.DEVNULL
    p=subprocess.Popen([sys.argv[1],how,which],stdout=w if which=="out" or both else null,stderr=w if which=="err" or both else null); os.close(w)
    if how=="wait": time.sleep(1.5); p.send_signal(signal.SIGTERM); t=time.time()
    try: res=f"exit {p.wait(7)} after {time.time()-t:.2f} s"
    except subprocess.TimeoutExpired:
        try: main=open(f"/proc/{p.pid}/syscall").read().split()[0]
        except Exception as e: main=str(e)
        res=f"HANGS, still there after 7 s (main thread in system call {main})"; p.kill(); p.wait()
    print(f"sink {which}{', both streams stuck' if both else ''}, {how}: {res}",flush=True); os.close(r)
T=[threading.Thread(target=one,args=(h,s,b)) for h in ("return","exitProcess","_exit","wait") for s in ("err","out") for b in (False,True)]
[x.start() for x in T]; [x.join() for x in T]
