# host

Facts about the process kern runs in, answered once so that every kern module reads them the same way: which OS this
is, this process's effective user on the JVM, and whether JavaScript runs on Node.

It is not meant for your code. Everything in it is marked `@InternalKernApi`, so using it warns, and it may change in
any release. It is published only because the kern modules that use it are.

**Targets:** the same as [`kern:env`](../env/README.md).

## The facts

- **`hostOs`**, from common code on every target. A native build knows its OS from the target it was built for. The
  JVM reads `os.name` once: a name holding `mac` or `darwin` is macOS, then one holding `win` is Windows, `Linux` is
  Linux, anything else `Other`. Android is `Android`, also on its JVM. Node reads `process.platform`; a browser and a
  WASI host answer `Other`.
- **`linuxFfmProblem`** on the JVM and Android: why this JVM cannot call Linux's libc through the foreign function
  API with kern's constants, which hold for x86_64 and aarch64 Linux only.
- **`effectiveUserId`** on the JVM: the owner of Linux's `/proc/self`, as `geteuid` answers natively; elsewhere the
  JDK's `UnixSystem` uid, the real one; null where neither answers, as on Windows.
- **`isNode()`** on js and wasmJs.

The environment's variables are not among these facts: Linux and macOS export no variable naming the OS. Those are
[`kern:env`](../env/README.md)'s.
