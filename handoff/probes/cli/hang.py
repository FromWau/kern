import subprocess,sys,time,os
r,w=os.pipe()
p=subprocess.Popen(["build/bin/linuxX64/debugExecutable/trial.kexe"]+sys.argv[1:],stdout=subprocess.DEVNULL,stderr=w)
time.sleep(12)
if p.poll() is None:
  print("still running")
  print(subprocess.run(["gdb","-p",str(p.pid),"-batch","-ex","thread apply all bt 14"],capture_output=True,text=True,timeout=60).stdout[-9000:])
  # does draining release it?
  t=time.time(); n=0
  os.set_blocking(r,False)
  while p.poll() is None and time.time()-t<10:
    try: n+=len(os.read(r,65536))
    except BlockingIOError: time.sleep(.05)
  print("drained",n,"exit",p.poll(),time.time()-t)
  if p.poll() is None: p.kill()
else: print("exit",p.poll())
