import subprocess,os,time,sys
# stderr is a pipe that is open but never read.
for how in ("return","exitProcess","_exit"):
    r,w=os.pipe(); t=time.time()
    p=subprocess.Popen([sys.argv[1],how],stderr=w,stdout=subprocess.PIPE); os.close(w)
    try: code=p.wait(8); res=f"exit {code} after {time.time()-t:.2f} s"
    except subprocess.TimeoutExpired:
        ws=[(open(f"/proc/{p.pid}/task/{x}/comm").read().strip(),open(f"/proc/{p.pid}/task/{x}/wchan").read()) for x in os.listdir(f"/proc/{p.pid}/task")]
        res=f"HANGS (8 s) {ws}"; p.kill(); p.wait()
    print(how,p.stdout.read().decode().strip()[:110],"|",res); os.close(r)
