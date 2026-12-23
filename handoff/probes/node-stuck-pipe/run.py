import subprocess,time,sys
for args in (['log'],['log','exit'],['sync'],):
    p=subprocess.Popen(['node',sys.argv[1],*args],stdout=subprocess.PIPE,stderr=subprocess.PIPE)
    t=time.time()
    try: p.wait(4); r='ended code %s after %.2f s'%(p.returncode,time.time()-t)
    except subprocess.TimeoutExpired: r='STILL RUNNING after 4 s'; p.kill()
    print(args,r,p.stderr.read().decode().strip(),'| bytes in pipe',len(p.stdout.read()))
